package dev.fugu.life.companion;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import dev.fugu.api.skill.BossProcessingRewards;
import dev.fugu.api.skill.LifeSkillService;
import dev.fugu.api.skill.LifeSkillService.ActivityRecordResult;
import dev.fugu.api.skill.LifeSkillService.ActivityRecordStatus;
import dev.fugu.api.skill.LifeSkillService.BranchState;
import dev.fugu.api.skill.LifeSkillService.CanonicalParentId;
import dev.fugu.api.skill.LifeSkillService.LifeActivityEvent;
import dev.fugu.api.skill.LifeSkillService.LifeJobKey;
import dev.fugu.api.skill.LifeSkillService.RewardBranch;
import dev.fugu.life.ledger.LifeClock;

/**
 * B-268 end-to-end (temp DB): all four boss-processing actions grant the
 * frozen job XP (8/40/55/20 base XP per unit), halved for non-main jobs
 * under B-284 (no main job set), through
 * {@code LifeCompanionUiService.lifeSkillService()}, freeze only the
 * {@code JOB_XP} branch, create no coin payout rows, and reject unknown
 * actions / unregistered parents / ineligible branches without DB writes.
 */
class LifeBossProcessingActivityTest {

    @TempDir
    Path tempDir;

    private static final UUID PLAYER = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID WORLD = UUID.fromString("00000000-0000-4000-8000-000000000010");
    private static final Instant T0 = Instant.parse("2026-12-19T10:00:00+09:00");

    private LifeCompanionUiService service;

    @BeforeEach
    void setUp() throws Exception {
        service = new LifeCompanionUiService(tempDir.resolve("life.db"), new LifeClock(T0), false);
    }

    @AfterEach
    void tearDown() {
        if (service != null) {
            service.close();
        }
    }

    private long queryLong(String sql) throws Exception {
        return service.engine().read(conn -> {
            try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
                return rs.next() ? rs.getLong(1) : -1L;
            }
        }).get();
    }

    private String queryString(String sql) throws Exception {
        return service.engine().read(conn -> {
            try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
                return rs.next() ? rs.getString(1) : null;
            }
        }).get();
    }

    private long totalXp(int jobId) throws Exception {
        return queryLong("SELECT total_xp FROM life_job_progress WHERE player_uuid='" + PLAYER
                + "' AND job_id=" + jobId);
    }

    @Test
    void fourActionsGrantFrozenXpOnlyAndNoCoinPayoutRows() throws Exception {
        LifeSkillService life = service.externalSkillService();
        assertNotNull(life);
        assertSame(life, service.externalSkillService());

        ActivityRecordResult refine = BossProcessingRewards.record(
                life, "boss_refine", PLAYER, WORLD.toString(), 2, T0);
        ActivityRecordResult cook = BossProcessingRewards.record(
                life, "boss_cook", PLAYER, WORLD.toString(), 1, T0);
        ActivityRecordResult brew = BossProcessingRewards.record(
                life, "boss_brew", PLAYER, WORLD.toString(), 1, T0);
        ActivityRecordResult tool = BossProcessingRewards.record(
                life, "boss_tool", PLAYER, WORLD.toString(), 3, T0);

        for (ActivityRecordResult result : List.of(refine, cook, brew, tool)) {
            assertEquals(ActivityRecordStatus.ACCEPTED, result.status());
            assertEquals("OK", result.reasonCode());
            assertTrue(result.canonicalParentId().contains(":boss_processing:"),
                    result.canonicalParentId());
            assertEquals(Set.of(RewardBranch.JOB_XP), result.branchOutcomes().keySet());
            assertEquals(BranchState.COMPLETED,
                    result.branchOutcomes().get(RewardBranch.JOB_XP).state());
        }

        // No main jobs are set (openUi never ran): B-284 non-main halves work XP.
        assertEquals(8L, totalXp(0)); // MINER base 8 x 2 = 16, halved to 8
        assertEquals(20L, totalXp(1)); // HARVESTER_CHEF base 40 x 1, halved to 20
        assertEquals(27L, totalXp(4)); // ALCHEMIST base 55 x 1, halved/floored to 27 (carry 5,000)
        assertEquals(30L, totalXp(3)); // BLACKSMITH base 20 x 3 = 60, halved to 30
        assertEquals(8L, life.getProfile(PLAYER).totalXp().get(LifeJobKey.MINER));
        assertEquals(20L, life.getProfile(PLAYER).totalXp().get(LifeJobKey.HARVESTER_CHEF));
        assertEquals(27L, life.getProfile(PLAYER).totalXp().get(LifeJobKey.ALCHEMIST));
        assertEquals(30L, life.getProfile(PLAYER).totalXp().get(LifeJobKey.BLACKSMITH));

        assertEquals(0L, queryLong("SELECT COUNT(*) FROM life_payout_outbox"));
        assertEquals(4L, queryLong("SELECT COUNT(*) FROM life_activity_parents"));
        // Every frozen parent froze exactly the JOB_XP branch.
        assertEquals(4L, queryLong(
                "SELECT COUNT(*) FROM life_activity_branch_reservations WHERE reward_branch='JOB_XP'"));
        assertEquals(0L, queryLong(
                "SELECT COUNT(*) FROM life_activity_branch_reservations WHERE reward_branch!='JOB_XP'"));
        assertEquals("JOB_XP", queryString(
                "SELECT frozen_eligible_branches_csv FROM life_activity_parents "
                        + "WHERE action_key='boss_refine'"));
        assertEquals(2L, queryLong(
                "SELECT count FROM life_activity_parents WHERE action_key='boss_refine'"));
        assertEquals(1L, life.getJobLevel(PLAYER, LifeJobKey.MINER));
    }

    @Test
    void unknownActionAndOutOfRangeCountsRejectedWithoutDbWrites() throws Exception {
        LifeSkillService life = service.lifeSkillService();

        assertEquals(ActivityRecordStatus.REJECTED, BossProcessingRewards.record(
                life, "boss_unknown", PLAYER, WORLD.toString(), 1, T0).status());
        assertEquals(ActivityRecordStatus.REJECTED, BossProcessingRewards.record(
                life, "boss_refine", PLAYER, WORLD.toString(), 0, T0).status());
        assertEquals(ActivityRecordStatus.REJECTED, BossProcessingRewards.record(
                life, "boss_refine", PLAYER, WORLD.toString(), 65, T0).status());
        assertEquals(ActivityRecordStatus.REJECTED, BossProcessingRewards.record(
                life, "boss_brew", PLAYER, WORLD.toString(), 4, T0).status());
        assertEquals(ActivityRecordStatus.REJECTED, BossProcessingRewards.record(
                life, "boss_tool", PLAYER, WORLD.toString(), 65, T0).status());

        assertEquals(0L, queryLong("SELECT COUNT(*) FROM life_activity_parents"));
        assertEquals(0L, queryLong("SELECT COUNT(*) FROM life_payout_outbox"));
    }

    @Test
    void directEventWithUnregisteredParentKindIsRejected() throws Exception {
        LifeSkillService life = service.lifeSkillService();
        String nonce = UUID.randomUUID().toString();
        LifeActivityEvent event = new LifeActivityEvent(
                "fugu_life",
                "boss:boss_refine:" + PLAYER + ":" + nonce,
                new CanonicalParentId("fugu_life", "unregistered_kind",
                        List.of(WORLD.toString(), PLAYER.toString(), nonce)),
                Set.of(RewardBranch.JOB_XP),
                PLAYER, LifeJobKey.MINER, "boss_refine", 1, T0, 1, "0".repeat(64));

        ActivityRecordResult result = life.recordActivity(event);
        assertEquals(ActivityRecordStatus.REJECTED, result.status());
        assertEquals("SOURCE_NOT_REGISTERED", result.reasonCode());
        assertEquals(0L, queryLong("SELECT COUNT(*) FROM life_activity_parents"));
    }

    @Test
    void directEventRequestingCoinBranchIsBranchNotEligible() throws Exception {
        LifeSkillService life = service.lifeSkillService();
        String nonce = UUID.randomUUID().toString();
        LifeActivityEvent event = new LifeActivityEvent(
                "fugu_life",
                "boss:boss_refine:" + PLAYER + ":" + nonce,
                new CanonicalParentId("fugu_life", "boss_processing",
                        List.of(WORLD.toString(), PLAYER.toString(), nonce)),
                Set.of(RewardBranch.JOB_XP, RewardBranch.COIN_PAYOUT),
                PLAYER, LifeJobKey.MINER, "boss_refine", 1, T0, 1, "0".repeat(64));

        ActivityRecordResult result = life.recordActivity(event);
        assertEquals(ActivityRecordStatus.REJECTED, result.status());
        assertEquals("BRANCH_NOT_ELIGIBLE", result.reasonCode());
        assertEquals(BranchState.REJECTED_NOT_ELIGIBLE,
                result.branchOutcomes().get(RewardBranch.COIN_PAYOUT).state());
        assertEquals(0L, queryLong("SELECT COUNT(*) FROM life_activity_parents"));
        assertEquals(0L, queryLong("SELECT COUNT(*) FROM life_payout_outbox"));
    }

    @Test
    void bossProcessingParentSpecAndPricingAreWiredInProductionService() throws Exception {
        // Production source contract: pricing registration, parent spec and the
        // ServicesManager register/unregister wiring in the plugin entry point.
        String uiSource = Files.readString(Path.of(
                "src/main/java/dev/fugu/life/companion/LifeCompanionUiService.java"),
                StandardCharsets.UTF_8);
        assertTrue(uiSource.contains("LifeBossProcessingPricing.registerInto(this.productionPricing);"),
                "production pricing must register boss processing");
        assertTrue(uiSource.contains("\"boss_processing\", 3"),
                "boss_processing parent spec (3 components) must be registered");
        assertTrue(uiSource.contains("public LifeSkillService lifeSkillService()"),
                "lifeSkillService() accessor must exist");

        String pluginSource = Files.readString(Path.of(
                "src/main/java/dev/fugu/life/plugin/FuguLifePlugin.java"),
                StandardCharsets.UTF_8);
        assertTrue(pluginSource.contains(
                "getServer().getServicesManager().register(LifeSkillService.class, lifeSkillServiceProvider, this, ServicePriority.Normal)"),
                "FuguLifePlugin must register the single external LifeSkillService provider on enable");
        assertTrue(pluginSource.contains("unregister(LifeSkillService.class, lifeSkillServiceProvider)"),
                "FuguLifePlugin must unregister LifeSkillService on disable");
        assertTrue(pluginSource.contains("service.externalSkillService()"),
                "provider must be externalSkillService()");
        assertFalse(pluginSource.contains("register(LifeSkillService.class, service.lifeSkillService()"),
                "duplicate internal provider registration is forbidden");
        assertFalse(pluginSource.contains("register(LifeSkillService.class, lifeSkillServiceProvider, this, ServicePriority.Lowest)"),
                "registration priority must be Normal");
    }
}
