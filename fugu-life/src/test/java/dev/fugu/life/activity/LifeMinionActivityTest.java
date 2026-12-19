package dev.fugu.life.activity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import dev.fugu.api.combat.LifeRuneXpSpi;
import dev.fugu.api.life.LifeActivityAcceptanceQuery;
import dev.fugu.api.skill.LifeSkillService;
import dev.fugu.api.skill.LifeSkillService.AttributedActivityRequest;
import dev.fugu.api.skill.LifeSkillService.AttributedActivityResult;
import dev.fugu.api.skill.LifeSkillService.BranchState;
import dev.fugu.api.skill.LifeSkillService.CanonicalParentId;
import dev.fugu.api.skill.LifeSkillService.LifeJobKey;
import dev.fugu.api.skill.LifeSkillService.RewardBranch;
import dev.fugu.life.companion.LifeCompanionUiService;
import dev.fugu.life.db.LifeSingleWriterSqliteEngine;
import dev.fugu.life.ledger.LedgerSqlSupport;
import dev.fugu.life.ledger.LifeClock;

/**
 * B-302 L2: minion attributed recording ({@code fugu_minions}, JOB_XP only) against a temp DB
 * with a fixed clock — CONFIRMED main/sub multipliers, no-write DAY_MISMATCH, duplicate saved-day
 * answers, temporary/clock/maintenance blocks, quarantine precedence, (actionKey, job)
 * allow-list, count/digest validation, acceptance inquiry, and production wiring.
 */
class LifeMinionActivityTest {

    @TempDir
    Path tempDir;

    private static final UUID PLAYER = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final String DAY = "2026-12-13";
    private static final String PREV_DAY = "2026-12-12";
    private static final Instant T0 = Instant.parse("2026-12-13T10:00:00+09:00");

    private LifeSingleWriterSqliteEngine engine;
    private LifeClock clock;
    private AtomicBoolean maintenance;
    private LifeActivityService service;
    private LifeActivityAcceptanceQueryImpl acceptanceQuery;

    @BeforeEach
    void setUp() throws Exception {
        engine = LifeSingleWriterSqliteEngine.open(tempDir.resolve("life.db"));
        clock = new LifeClock(T0);
        maintenance = new AtomicBoolean(false);
        ActionPricingTable table = new ActionPricingTable();
        LifeMinionPricing.registerInto(table);
        service = new LifeActivityService(engine, RegisteredSourceRegistry.createDefault(), table,
                clock, version -> java.util.Optional.empty(), maintenance::get);
        acceptanceQuery = new LifeActivityAcceptanceQueryImpl(engine);
    }

    @AfterEach
    void tearDown() {
        if (engine != null) {
            engine.close();
        }
    }

    private static String digest(String seed) {
        return LedgerSqlSupport.sha256Hex("digest-" + seed);
    }

    private static String operationId(String seed) {
        return "minion-xp-" + LedgerSqlSupport.sha256Hex("op-" + seed);
    }

    private static CanonicalParentId parent(String seed) {
        return new CanonicalParentId("minion", "xp", List.of(
                PLAYER.toString(), "42_1",
                LedgerSqlSupport.sha256Hex("event-" + seed).substring(0, 32)));
    }

    private static AttributedActivityRequest request(String seed, LifeJobKey job, String actionKey,
                                                       int count, String attributionDayKey) {
        return new AttributedActivityRequest(
                "fugu_minions", operationId(seed), parent(seed), PLAYER, job, actionKey, count,
                T0, 1, digest(seed), attributionDayKey);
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

    private Map<String, Long> snapshotCounts() throws Exception {
        Map<String, Long> counts = new java.util.LinkedHashMap<>();
        for (String table : List.of(
                "life_activity_parents", "life_activity_branch_reservations",
                "life_activity_branch_claims", "life_payout_outbox", "life_request_journal",
                "life_profiles", "life_job_progress", "life_clock_state", "life_audit_log",
                "life_mastery_ledger")) {
            counts.put(table, queryLong("SELECT COUNT(*) FROM " + table));
        }
        return counts;
    }

    private String clockRow() throws Exception {
        return queryString("SELECT max_accepted_at_ms || '/' || max_day_key FROM life_clock_state");
    }

    private void seedMainJob(LifeJobKey job) throws Exception {
        engine.execute(conn -> {
            try (Statement st = conn.createStatement()) {
                st.executeUpdate("INSERT INTO life_profiles(player_uuid, main_job_0, "
                        + "state_version, main_jobs_version, updated_at_ms) VALUES('"
                        + PLAYER + "'," + job.stableId() + ",1,0," + T0.toEpochMilli() + ")");
                st.executeUpdate("INSERT INTO life_job_progress(player_uuid, job_id) VALUES('"
                        + PLAYER + "'," + job.stableId() + ")");
            }
            return null;
        });
    }

    @Test
    void confirmedMainJobGrantsOnlyJobXpWithMainMultiplier() throws Exception {
        seedMainJob(LifeJobKey.MINER);
        AttributedActivityResult result = service.recordAttributedActivity(
                request("main-1", LifeJobKey.MINER, "minion_action_miner", 20, DAY));
        assertEquals(AttributedActivityResult.Status.CONFIRMED, result.status());
        assertEquals("OK", result.reasonCode());
        assertEquals(DAY, result.acceptedDayKey());
        String canon = parent("main-1").canonicalString();
        assertEquals(canon, result.canonicalParentId());
        assertEquals(BranchState.COMPLETED,
                result.branchOutcomes().get(RewardBranch.JOB_XP).state());
        assertEquals("job_xp:" + canon,
                result.branchOutcomes().get(RewardBranch.JOB_XP).resultId());
        // Main job: 20 base XP x 120% = 24 gained, exactly once.
        assertEquals(24L, queryLong("SELECT total_xp FROM life_job_progress WHERE player_uuid='"
                + PLAYER + "' AND job_id=0"));
        assertEquals(1L, queryLong("SELECT COUNT(*) FROM life_activity_parents WHERE day_key='" + DAY + "'"));
        assertEquals(1L, queryLong("SELECT COUNT(*) FROM life_activity_branch_reservations"));
        assertEquals("JOB_XP", queryString("SELECT reward_branch FROM life_activity_branch_reservations"));
        assertEquals(1L, queryLong("SELECT COUNT(*) FROM life_activity_branch_claims"));
        // No coin payout, no quest progress, no rune branch for minions.
        assertEquals(0L, queryLong("SELECT COUNT(*) FROM life_payout_outbox"));
    }

    @Test
    void confirmedSubJobGrantsHalfXp() throws Exception {
        AttributedActivityResult result = service.recordAttributedActivity(
                request("sub-1", LifeJobKey.ANGLER, "minion_action_fisher", 20, DAY));
        assertEquals(AttributedActivityResult.Status.CONFIRMED, result.status());
        assertEquals(DAY, result.acceptedDayKey());
        // Sub job: 20 base XP x 50% = 10 gained.
        assertEquals(10L, queryLong("SELECT total_xp FROM life_job_progress WHERE player_uuid='"
                + PLAYER + "' AND job_id=2"));
        assertEquals(0L, queryLong("SELECT COUNT(*) FROM life_payout_outbox"));
    }

    @Test
    void dayMismatchWritesNothingAtAll() throws Exception {
        assertEquals(AttributedActivityResult.Status.CONFIRMED,
                service.recordAttributedActivity(
                        request("base-1", LifeJobKey.MINER, "minion_action_miner", 5, DAY)).status());
        Map<String, Long> before = snapshotCounts();
        String clockBefore = clockRow();
        AttributedActivityResult result = service.recordAttributedActivity(
                request("late-1", LifeJobKey.MINER, "minion_action_miner", 30, PREV_DAY));
        assertEquals(AttributedActivityResult.Status.DAY_MISMATCH, result.status());
        assertEquals(DAY, result.acceptedDayKey());
        assertEquals(BranchState.PENDING_NOT_APPLIED,
                result.branchOutcomes().get(RewardBranch.JOB_XP).state());
        // Every related table and the clock watermark keep their saved values/counts.
        assertEquals(before, snapshotCounts());
        assertEquals(clockBefore, clockRow());
    }

    @Test
    void duplicateReturnsSavedDayAndDoesNotDoubleGrant() throws Exception {
        AttributedActivityRequest req =
                request("dup-1", LifeJobKey.MINER, "minion_action_miner", 10, DAY);
        assertEquals(AttributedActivityResult.Status.CONFIRMED,
                service.recordAttributedActivity(req).status());
        assertEquals(5L, queryLong("SELECT total_xp FROM life_job_progress WHERE player_uuid='"
                + PLAYER + "' AND job_id=0"));

        AttributedActivityResult again = service.recordAttributedActivity(req);
        assertEquals(AttributedActivityResult.Status.DUPLICATE, again.status());
        assertEquals(DAY, again.acceptedDayKey());

        // Next business day: the duplicate still answers with the saved parent's day, no re-grant.
        clock.set(T0.plus(Duration.ofDays(1)));
        AttributedActivityResult nextDay = service.recordAttributedActivity(req);
        assertEquals(AttributedActivityResult.Status.DUPLICATE, nextDay.status());
        assertEquals(DAY, nextDay.acceptedDayKey());
        assertEquals(5L, queryLong("SELECT total_xp FROM life_job_progress WHERE player_uuid='"
                + PLAYER + "' AND job_id=0"));
        assertEquals(1L, queryLong("SELECT COUNT(*) FROM life_activity_branch_claims"));
        assertEquals(1L, queryLong("SELECT COUNT(*) FROM life_activity_parents"));
    }

    @Test
    void temporaryUnavailableMaintenanceAndClockRegressionBlockWithoutWrites() throws Exception {
        service.setTemporaryUnavailable(true);
        AttributedActivityResult blocked = service.recordAttributedActivity(
                request("tmp-1", LifeJobKey.MINER, "minion_action_miner", 10, DAY));
        assertEquals(AttributedActivityResult.Status.TEMPORARILY_BLOCKED, blocked.status());
        assertEquals("TEMPORARY_QUERY_UNAVAILABLE", blocked.reasonCode());
        assertNull(blocked.acceptedDayKey());
        assertEquals(0L, queryLong("SELECT COUNT(*) FROM life_activity_parents"));
        service.setTemporaryUnavailable(false);

        maintenance.set(true);
        AttributedActivityResult maintained = service.recordAttributedActivity(
                request("mnt-1", LifeJobKey.MINER, "minion_action_miner", 10, DAY));
        assertEquals(AttributedActivityResult.Status.TEMPORARILY_BLOCKED, maintained.status());
        assertEquals("CORE_MAINTENANCE_BLOCKED", maintained.reasonCode());
        assertEquals(0L, queryLong("SELECT COUNT(*) FROM life_activity_parents"));
        maintenance.set(false);

        assertEquals(AttributedActivityResult.Status.CONFIRMED,
                service.recordAttributedActivity(
                        request("clk-base", LifeJobKey.MINER, "minion_action_miner", 3, DAY)).status());
        clock.set(T0.minus(Duration.ofHours(1)));
        AttributedActivityResult regressed = service.recordAttributedActivity(
                request("clk-1", LifeJobKey.MINER, "minion_action_miner", 10, DAY));
        assertEquals(AttributedActivityResult.Status.TEMPORARILY_BLOCKED, regressed.status());
        assertEquals("CLOCK_REGRESSION_BLOCKED", regressed.reasonCode());
        assertEquals(1L, queryLong("SELECT COUNT(*) FROM life_activity_parents"));
        clock.set(T0);
    }

    @Test
    void quarantinedParentAnswersBeforeTemporaryBlock() throws Exception {
        assertEquals(AttributedActivityResult.Status.CONFIRMED,
                service.recordAttributedActivity(
                        request("q-1", LifeJobKey.EXPLORER, "minion_action_slayer", 7, DAY)).status());
        String canon = parent("q-1").canonicalString();
        engine.execute(conn -> {
            try (Statement st = conn.createStatement()) {
                st.executeUpdate("UPDATE life_activity_parents SET parent_status='QUARANTINED_CONFLICT' "
                        + "WHERE canonical_parent_id='" + canon + "'");
            }
            return null;
        });
        service.setTemporaryUnavailable(true);
        AttributedActivityResult result = service.recordAttributedActivity(
                request("q-1", LifeJobKey.EXPLORER, "minion_action_slayer", 7, DAY));
        assertEquals(AttributedActivityResult.Status.QUARANTINED_CONFLICT, result.status());
        assertEquals("ALREADY_QUARANTINED", result.reasonCode());
        assertEquals(DAY, result.acceptedDayKey());
        assertEquals(BranchState.QUARANTINED_CONFLICT,
                result.branchOutcomes().get(RewardBranch.JOB_XP).state());
        service.setTemporaryUnavailable(false);
    }

    @Test
    void wrongActionJobPairingAndUnknownActionRejectedWithoutWrites() throws Exception {
        AttributedActivityResult wrongJob = service.recordAttributedActivity(
                request("bad-1", LifeJobKey.ANGLER, "minion_action_miner", 10, DAY));
        assertEquals(AttributedActivityResult.Status.REJECTED, wrongJob.status());
        assertEquals("INVALID_EVENT_PAYLOAD", wrongJob.reasonCode());
        assertNull(wrongJob.acceptedDayKey());

        AttributedActivityResult unknownAction = service.recordAttributedActivity(
                request("bad-2", LifeJobKey.MINER, "minion_action_unknown", 10, DAY));
        assertEquals(AttributedActivityResult.Status.REJECTED, unknownAction.status());

        AttributedActivityRequest wrongSource = new AttributedActivityRequest(
                "fugu_life", operationId("bad-3"), parent("bad-3"), PLAYER,
                LifeJobKey.MINER, "minion_action_miner", 10, T0, 1, digest("bad-3"), DAY);
        AttributedActivityResult unregistered = service.recordAttributedActivity(wrongSource);
        assertEquals(AttributedActivityResult.Status.REJECTED, unregistered.status());
        assertEquals("SOURCE_NOT_REGISTERED", unregistered.reasonCode());
        assertEquals(0L, queryLong("SELECT COUNT(*) FROM life_activity_parents"));
    }

    @Test
    void countDigestAndEvidenceValidationRejectedWithoutWrites() throws Exception {
        List<AttributedActivityRequest> invalid = List.of(
                request("v-count0", LifeJobKey.MINER, "minion_action_miner", 0, DAY),
                request("v-count501", LifeJobKey.MINER, "minion_action_miner", 501, DAY),
                new AttributedActivityRequest("fugu_minions", operationId("v-digest"),
                        parent("v-digest"), PLAYER, LifeJobKey.MINER, "minion_action_miner", 10,
                        T0, 1, "short", DAY),
                new AttributedActivityRequest("fugu_minions", operationId("v-upper"),
                        parent("v-upper"), PLAYER, LifeJobKey.MINER, "minion_action_miner", 10,
                        T0, 1, "A".repeat(64), DAY),
                new AttributedActivityRequest("fugu_minions", operationId("v-ver"),
                        parent("v-ver"), PLAYER, LifeJobKey.MINER, "minion_action_miner", 10,
                        T0, 0, digest("v-ver"), DAY),
                request("v-day", LifeJobKey.MINER, "minion_action_miner", 10, "2026-13-40"));
        for (AttributedActivityRequest req : invalid) {
            AttributedActivityResult result = service.recordAttributedActivity(req);
            assertEquals(AttributedActivityResult.Status.REJECTED, result.status(),
                    () -> "expected rejection for " + req.operationId());
            assertEquals("INVALID_EVENT_PAYLOAD", result.reasonCode());
        }
        assertEquals(0L, queryLong("SELECT COUNT(*) FROM life_activity_parents"));
        assertEquals(0L, queryLong("SELECT COUNT(*) FROM life_clock_state"));
    }

    @Test
    void operationConflictQuarantinesDifferentParentBeforeDayCheck() throws Exception {
        AttributedActivityRequest first =
                request("conf-1", LifeJobKey.MINER, "minion_action_miner", 10, DAY);
        assertEquals(AttributedActivityResult.Status.CONFIRMED,
                service.recordAttributedActivity(first).status());
        // Same (source, operation) bound to a different parent, with a mismatched attribution
        // day: the conflict judgement (step 3) precedes the day check (step 4).
        AttributedActivityRequest conflicting = new AttributedActivityRequest(
                "fugu_minions", first.operationId(), parent("conf-2"), PLAYER,
                LifeJobKey.MINER, "minion_action_miner", 10, T0, 1, digest("conf-2"), PREV_DAY);
        AttributedActivityResult result = service.recordAttributedActivity(conflicting);
        assertEquals(AttributedActivityResult.Status.QUARANTINED_CONFLICT, result.status());
        assertEquals("PARENT_CONFLICT", result.reasonCode());
        assertNull(result.acceptedDayKey());
        String canon = parent("conf-1").canonicalString();
        assertEquals("QUARANTINED_CONFLICT", queryString(
                "SELECT parent_status FROM life_activity_parents WHERE canonical_parent_id='" + canon + "'"));
        assertEquals(1L, queryLong("SELECT COUNT(*) FROM life_activity_parents"));
        assertEquals(1L, queryLong("SELECT COUNT(*) FROM life_activity_branch_claims"));
    }

    @Test
    void acceptanceQueryReturnsAcceptedContentAndDistinguishesAbsence() throws Exception {
        AttributedActivityRequest req =
                request("acc-1", LifeJobKey.BLACKSMITH, "minion_action_crafter", 15, DAY);
        assertEquals(AttributedActivityResult.Status.CONFIRMED,
                service.recordAttributedActivity(req).status());

        LifeActivityAcceptanceQuery.LookupResult found =
                acceptanceQuery.find("fugu_minions", req.operationId());
        assertEquals(LifeActivityAcceptanceQuery.LookupStatus.FOUND, found.status());
        var receipt = found.receipt();
        assertEquals(req.parentId().canonicalString(), receipt.canonicalParentId());
        assertEquals("fugu_minions", receipt.sourceId());
        assertEquals(req.operationId(), receipt.operationId());
        assertEquals(PLAYER, receipt.playerId());
        assertEquals(LifeJobKey.BLACKSMITH, receipt.job());
        assertEquals("minion_action_crafter", receipt.actionKey());
        assertEquals(15, receipt.count());
        assertEquals(req.evidenceDigest(), receipt.evidenceDigest());
        assertEquals(DAY, receipt.acceptedDayKey());
        assertEquals("ACTIVE", receipt.parentStatus());
        assertEquals(BranchState.COMPLETED,
                receipt.branchOutcomes().get(RewardBranch.JOB_XP).state());
        assertEquals("job_xp:" + req.parentId().canonicalString(),
                receipt.branchOutcomes().get(RewardBranch.JOB_XP).resultId());
        assertTrue(acceptanceQuery.findReceipt("fugu_minions", req.operationId()).isPresent());

        LifeActivityAcceptanceQuery.LookupResult missing =
                acceptanceQuery.find("fugu_minions", operationId("acc-absent"));
        assertEquals(LifeActivityAcceptanceQuery.LookupStatus.NOT_FOUND, missing.status());
        assertNull(missing.receipt());
        assertTrue(acceptanceQuery.findReceipt("fugu_minions", operationId("acc-absent")).isEmpty());

        // A closed engine cannot answer: LOOKUP_UNAVAILABLE, never NOT_FOUND.
        engine.close();
        LifeActivityAcceptanceQuery.LookupResult unavailable =
                acceptanceQuery.find("fugu_minions", req.operationId());
        assertEquals(LifeActivityAcceptanceQuery.LookupStatus.LOOKUP_UNAVAILABLE, unavailable.status());
        assertNull(unavailable.receipt());
    }

    @Test
    void noopProviderReportsUnsupported() {
        AttributedActivityResult result = LifeSkillService.NOOP.recordAttributedActivity(
                request("noop-1", LifeJobKey.MINER, "minion_action_miner", 10, DAY));
        assertEquals(AttributedActivityResult.Status.UNSUPPORTED, result.status());
        assertNull(result.acceptedDayKey());
        assertEquals(LifeActivityAcceptanceQuery.LookupStatus.LOOKUP_UNAVAILABLE,
                LifeActivityAcceptanceQuery.NOOP.find("fugu_minions", operationId("x")).status());
    }

    @Test
    void minionPricingTableAllowListAndDefaultRegistry() {
        ActionPricingTable table = new ActionPricingTable();
        LifeMinionPricing.registerInto(table);
        assertEquals(6, LifeMinionPricing.actionJobs().size());
        for (var entry : LifeMinionPricing.actionJobs().entrySet()) {
            var pricing = table.find(entry.getKey()).orElseThrow();
            assertEquals(0L, pricing.unitBaseMinor(), entry.getKey());
            assertEquals(1L, pricing.unitBaseXp(), entry.getKey());
            assertEquals(500, pricing.maxCount(), entry.getKey());
            assertEquals(1, pricing.pricingVersion(), entry.getKey());
            assertEquals("v1", pricing.taxPolicyVersion(), entry.getKey());
            assertEquals(java.util.Set.of(RewardBranch.JOB_XP), pricing.eligibleBranches(), entry.getKey());
            assertNull(pricing.byproductKeyOrNull(), entry.getKey());
            assertEquals(false, pricing.firstDiscovery(), entry.getKey());
            assertTrue(LifeMinionPricing.isAllowed(entry.getKey(), entry.getValue()), entry.getKey());
        }
        assertEquals(LifeJobKey.MINER, LifeMinionPricing.jobForAction("minion_action_miner").orElseThrow());
        assertEquals(LifeJobKey.HARVESTER_CHEF,
                LifeMinionPricing.jobForAction("minion_action_lumber").orElseThrow());
        assertEquals(LifeJobKey.HARVESTER_CHEF,
                LifeMinionPricing.jobForAction("minion_action_farmer").orElseThrow());
        assertEquals(LifeJobKey.ANGLER, LifeMinionPricing.jobForAction("minion_action_fisher").orElseThrow());
        assertEquals(LifeJobKey.BLACKSMITH,
                LifeMinionPricing.jobForAction("minion_action_crafter").orElseThrow());
        assertEquals(LifeJobKey.EXPLORER, LifeMinionPricing.jobForAction("minion_action_slayer").orElseThrow());
        assertTrue(LifeMinionPricing.jobForAction("collector").isEmpty());
        assertTrue(!LifeMinionPricing.isAllowed("minion_action_lumber", LifeJobKey.MINER));

        RegisteredSourceRegistry registry = RegisteredSourceRegistry.createDefault();
        assertTrue(registry.isRegistered("fugu_minions", parent("reg-1")));
        assertTrue(!registry.isRegistered("fugu_life", parent("reg-1")));
        assertTrue(!registry.isRegistered("fugu_minions",
                new CanonicalParentId("minion", "action", List.of("a", "b", "c"))));
        assertTrue(!registry.isRegistered("fugu_minions",
                new CanonicalParentId("minion", "xp", List.of("a", "b"))));
    }

    @Test
    void productionWiringThroughCompanionUiService() throws Exception {
        AtomicInteger outboxChanges = new AtomicInteger();
        try (LifeCompanionUiService ui = new LifeCompanionUiService(
                tempDir.resolve("ui.db"), new LifeClock(T0), false,
                LifeRuneXpSpi.NOOP, outboxChanges::incrementAndGet)) {
            AttributedActivityRequest req =
                    request("prod-1", LifeJobKey.HARVESTER_CHEF, "minion_action_farmer", 12, DAY);
            AttributedActivityResult confirmed =
                    ui.externalSkillService().recordAttributedActivity(req);
            assertEquals(AttributedActivityResult.Status.CONFIRMED, confirmed.status());
            assertEquals(DAY, confirmed.acceptedDayKey());
            assertEquals(1, outboxChanges.get());

            // Duplicate through the provider: no second callback, no double grant.
            AttributedActivityResult duplicate =
                    ui.externalSkillService().recordAttributedActivity(req);
            assertEquals(AttributedActivityResult.Status.DUPLICATE, duplicate.status());
            assertEquals(1, outboxChanges.get());

            // Day mismatch through the provider: still no callback.
            AttributedActivityResult mismatch = ui.externalSkillService().recordAttributedActivity(
                    request("prod-2", LifeJobKey.HARVESTER_CHEF, "minion_action_farmer", 12, PREV_DAY));
            assertEquals(AttributedActivityResult.Status.DAY_MISMATCH, mismatch.status());
            assertEquals(1, outboxChanges.get());

            LifeActivityAcceptanceQuery.LookupResult found =
                    ui.acceptanceQuery().find("fugu_minions", req.operationId());
            assertEquals(LifeActivityAcceptanceQuery.LookupStatus.FOUND, found.status());
            assertEquals(DAY, found.receipt().acceptedDayKey());
            assertEquals("minion_action_farmer", found.receipt().actionKey());
        }
    }
}
