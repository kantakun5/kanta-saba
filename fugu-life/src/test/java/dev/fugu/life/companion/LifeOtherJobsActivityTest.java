package dev.fugu.life.companion;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import dev.fugu.api.combat.LifeRuneXpSpi;
import dev.fugu.api.skill.LifeSkillService;
import dev.fugu.api.skill.LifeSkillService.ActivityRecordResult;
import dev.fugu.api.skill.LifeSkillService.ActivityRecordStatus;
import dev.fugu.api.skill.LifeSkillService.BranchState;
import dev.fugu.api.skill.LifeSkillService.RewardBranch;
import dev.fugu.life.core.LifeWireCodec;
import dev.fugu.life.ledger.LedgerSqlSupport;
import dev.fugu.life.ledger.LifeClock;

/**
 * B-245b Slice 3: the ten other-jobs recording methods end-to-end through
 * the shared engine (parent job/action/count, payout outbox, job XP,
 * 30% rune XP presence/source, deterministic duplicates, quest progress,
 * and invalid-input rejection without DB writes). Slice 4 additions: the
 * vanilla fishing parent is the shared {@code fishing:cast} shape, and
 * FuguFishing custom catches recorded through the external
 * {@code LifeSkillService} provider (source {@code fugu_fishing}) grant
 * the rarity-tier coin/XP with no {@code RUNE_XP} branch, bang the
 * outbox callback only on {@code ACCEPTED}, and grant nothing on a
 * deterministic resend.
 */
class LifeOtherJobsActivityTest {

    @TempDir
    Path tempDir;

    private static final UUID PLAYER = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID PLAYER2 = UUID.fromString("00000000-0000-4000-8000-000000000002");
    private static final UUID WORLD = UUID.fromString("00000000-0000-4000-8000-000000000010");
    private static final String DAY = "2026-12-13";
    private static final Instant T0 = Instant.parse("2026-12-13T10:00:00+09:00");

    private static final Set<RewardBranch> NO_RUNE = Set.of(
            RewardBranch.COIN_PAYOUT, RewardBranch.JOB_XP, RewardBranch.QUEST_PROGRESS);
    private static final Set<RewardBranch> WITH_RUNE = Set.of(
            RewardBranch.COIN_PAYOUT, RewardBranch.JOB_XP, RewardBranch.QUEST_PROGRESS,
            RewardBranch.RUNE_XP);

    private record RuneCall(UUID playerId, long baseXp, String sourceKey, String operationId) {
    }

    private final List<RuneCall> runeCalls = new ArrayList<>();
    private AtomicInteger outboxChanges;
    private LifeCompanionUiService service;

    @BeforeEach
    void setUp() throws Exception {
        outboxChanges = new AtomicInteger();
        LifeRuneXpSpi recording = new LifeRuneXpSpi() {
            @Override
            public void grantLifeRuneXp(UUID playerId, long baseXp, String sourceKey,
                                        String operationId) {
                runeCalls.add(new RuneCall(playerId, baseXp, sourceKey, operationId));
            }
        };
        service = new LifeCompanionUiService(tempDir.resolve("life.db"), new LifeClock(T0),
                false, recording, outboxChanges::incrementAndGet);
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

    private long totalXp(UUID player, int jobId) throws Exception {
        return queryLong("SELECT total_xp FROM life_job_progress WHERE player_uuid='"
                + player + "' AND job_id=" + jobId);
    }

    private long outboxValue(ActivityRecordResult result, String column) throws Exception {
        return queryLong("SELECT " + column + " FROM life_payout_outbox "
                + "WHERE source_event_id='" + result.canonicalParentId() + ":COIN_PAYOUT'");
    }

    private long reservedRuneXp(ActivityRecordResult result) throws Exception {
        return queryLong("SELECT reserved_rune_xp FROM life_activity_branch_reservations "
                + "WHERE canonical_parent_id='" + result.canonicalParentId()
                + "' AND reward_branch='RUNE_XP'");
    }

    private void assertParent(ActivityRecordResult result, int jobId, String actionKey,
                              int count) throws Exception {
        String where = " WHERE canonical_parent_id='" + result.canonicalParentId() + "'";
        assertEquals(jobId, queryLong("SELECT job_id FROM life_activity_parents" + where));
        assertEquals(actionKey, queryString("SELECT action_key FROM life_activity_parents" + where));
        assertEquals(count, queryLong("SELECT count FROM life_activity_parents" + where));
    }

    /** No quest set is seeded in the isolated tests: quest progress stays reserved. */
    private void assertAccepted(ActivityRecordResult result, Set<RewardBranch> expectedBranches) {
        assertEquals(ActivityRecordStatus.ACCEPTED, result.status());
        assertEquals(expectedBranches, result.branchOutcomes().keySet());
        assertEquals(BranchState.COMPLETED,
                result.branchOutcomes().get(RewardBranch.COIN_PAYOUT).state());
        assertEquals(BranchState.COMPLETED,
                result.branchOutcomes().get(RewardBranch.JOB_XP).state());
        assertEquals(BranchState.RESERVED_UNFINISHED,
                result.branchOutcomes().get(RewardBranch.QUEST_PROGRESS).state());
        if (expectedBranches.contains(RewardBranch.RUNE_XP)) {
            assertEquals(BranchState.COMPLETED,
                    result.branchOutcomes().get(RewardBranch.RUNE_XP).state());
        } else {
            assertNull(result.branchOutcomes().get(RewardBranch.RUNE_XP));
        }
    }

    private void assertNoRuneReservation(ActivityRecordResult result) throws Exception {
        assertEquals(0L, queryLong("SELECT COUNT(*) FROM life_activity_branch_reservations "
                + "WHERE canonical_parent_id='" + result.canonicalParentId()
                + "' AND reward_branch='RUNE_XP'"));
    }

    /** Slice 4: builds a FuguFishing custom-catch event (source {@code fugu_fishing}). */
    private LifeSkillService.LifeActivityEvent fishingEvent(UUID castUuid, String actionKey,
                                                            String speciesId, String rarity,
                                                            Instant completedAt) {
        LifeSkillService.CanonicalParentId parent =
                new LifeSkillService.CanonicalParentId("fishing", "cast",
                        List.of(castUuid.toString()));
        String evidenceDigest = LedgerSqlSupport.sha256Hex("fishing:catch:v1:" + PLAYER
                + ":" + speciesId + ":" + rarity + ":" + castUuid);
        return new LifeSkillService.LifeActivityEvent(
                "fugu_fishing", "fish:" + PLAYER + ":" + castUuid, parent, NO_RUNE,
                PLAYER, LifeSkillService.LifeJobKey.ANGLER, actionKey, 1, completedAt, 1,
                evidenceDigest);
    }

    /**
     * Slice 4: one external custom catch on a fresh (non-main Lv1) profile
     * grants the rarity tier's coin in full and its work XP halved (B-284:
     * {@code expectedXp} is the halved, floored gained XP) with no RUNE_XP branch.
     */
    private void assertSingleExternalFishingCatch(String actionKey, String speciesId,
                                                  String rarity, String castSuffix,
                                                  long expectedMinor, long expectedXp)
            throws Exception {
        UUID castUuid = UUID.fromString("00000000-0000-4000-8000-" + castSuffix);
        ActivityRecordResult result = service.externalSkillService().recordActivity(
                fishingEvent(castUuid, actionKey, speciesId, rarity, T0));
        assertAccepted(result, NO_RUNE);
        assertEquals("fishing:cast:v1:1:36/" + castUuid, result.canonicalParentId());
        assertParent(result, 2, actionKey, 1);
        assertEquals(expectedXp, totalXp(PLAYER, 2));
        assertEquals(expectedMinor, outboxValue(result, "gross_minor"));
        assertEquals(expectedMinor, outboxValue(result, "net_minor"));
        assertEquals(0L, outboxValue(result, "treasury_minor"));
        assertNoRuneReservation(result);
        assertEquals(1, outboxChanges.get());
        assertTrue(runeCalls.isEmpty());
    }

    @Test
    void cropHarvestGrantsSevenCoinsAndFiveXpWithoutRune() throws Exception {
        ActivityRecordResult result = service.recordCropHarvestActivity(
                PLAYER, "WHEAT", WORLD.toString(), 10, 64, -3, T0);
        assertAccepted(result, NO_RUNE);
        assertParent(result, 1, "farm_crop_harvest", 1);
        // Non-main (B-284): base 10 XP halved to 5; coin unchanged.
        assertEquals(5L, totalXp(PLAYER, 1));
        assertEquals(700L, outboxValue(result, "gross_minor"));
        assertEquals(700L, outboxValue(result, "net_minor"));
        assertEquals(0L, outboxValue(result, "treasury_minor"));
        assertNoRuneReservation(result);
        assertEquals(1, outboxChanges.get());
        assertTrue(runeCalls.isEmpty());
    }

    @Test
    void logBreakGrantsSevenCoinsAndFiveXpWithoutRune() throws Exception {
        ActivityRecordResult result = service.recordLogBreakActivity(
                PLAYER, "STRIPPED_OAK_LOG", WORLD.toString(), 10, 64, -3, T0);
        assertAccepted(result, NO_RUNE);
        assertParent(result, 1, "farm_log_break", 1);
        // Non-main (B-284): base 10 XP halved to 5; coin unchanged.
        assertEquals(5L, totalXp(PLAYER, 1));
        assertEquals(700L, outboxValue(result, "gross_minor"));
        assertEquals(700L, outboxValue(result, "net_minor"));
        assertNoRuneReservation(result);
        assertEquals(1, outboxChanges.get());
        assertTrue(runeCalls.isEmpty());
    }

    @Test
    void bambooBreakHasRuneBranchWithZeroFlooredReserve() throws Exception {
        ActivityRecordResult result = service.recordBambooBreakActivity(
                PLAYER, WORLD.toString(), 10, 70, -3, T0);
        assertAccepted(result, WITH_RUNE);
        assertParent(result, 1, "farm_bamboo_break", 1);
        // Non-main (B-284): base 2 XP halved to gained 1 XP.
        assertEquals(1L, totalXp(PLAYER, 1));
        assertEquals(100L, outboxValue(result, "gross_minor"));
        assertEquals(100L, outboxValue(result, "net_minor"));
        // Gained 1 XP * 30 / 100 floors to 0, so the SPI is never called for bamboo.
        assertEquals(0L, reservedRuneXp(result));
        assertEquals(1L, queryLong("SELECT COUNT(*) FROM life_activity_branch_reservations "
                + "WHERE canonical_parent_id='" + result.canonicalParentId()
                + "' AND reward_branch='RUNE_XP'"));
        assertEquals(1, outboxChanges.get());
        assertTrue(runeCalls.isEmpty());
    }

    @Test
    void livestockKindsGrantTenCoinsHalvedXpAndFlooredRune() throws Exception {
        List<UUID> entities = List.of(
                UUID.fromString("00000000-0000-4000-8000-000000000101"),
                UUID.fromString("00000000-0000-4000-8000-000000000102"),
                UUID.fromString("00000000-0000-4000-8000-000000000103"));
        List<ActivityRecordResult> results = new ArrayList<>();
        String[] kinds = {"breed", "shear", "milk"};
        for (int i = 0; i < kinds.length; i++) {
            ActivityRecordResult result = service.recordLivestockActivity(
                    PLAYER, kinds[i], WORLD.toString(), entities.get(i).toString(), T0);
            assertAccepted(result, WITH_RUNE);
            assertParent(result, 1, "farm_livestock", 1);
            // Non-main (B-284): base 15 XP halved (7, then 8 with xp carry, then 7);
            // every grant's rune reserve is gained * 30 / 100 floors to 2.
            assertEquals(2L, reservedRuneXp(result), "halved gained XP * 30 / 100 floors to 2");
            results.add(result);
        }
        assertEquals(3L, queryLong("SELECT COUNT(*) FROM life_activity_parents"));
        // 7 + 8 (carry consumed) + 7 = 22 gained XP in total.
        assertEquals(22L, totalXp(PLAYER, 1));
        assertEquals(3_000L, queryLong("SELECT SUM(gross_minor) FROM life_payout_outbox "
                + "WHERE player_uuid='" + PLAYER + "'"));
        assertEquals(3_000L, queryLong("SELECT SUM(net_minor) FROM life_payout_outbox "
                + "WHERE player_uuid='" + PLAYER + "'"));
        assertEquals(3, outboxChanges.get());
        assertEquals(3, runeCalls.size());
        for (RuneCall call : runeCalls) {
            assertEquals(PLAYER, call.playerId());
            assertEquals(2L, call.baseXp());
            assertEquals("life_livestock", call.sourceKey());
            assertTrue(call.operationId().startsWith("livestock:" + PLAYER + ":"),
                    call.operationId());
        }
    }

    /**
     * Seeds today's quest set with {@code jobId} frozen as the initial main
     * job, so slot 0 is a quest for that job and first recordings complete
     * the QUEST_PROGRESS branch (which is what lets a deterministic resend
     * report DUPLICATE instead of MIXED_PARTIAL_BRANCHES).
     */
    private void seedMainJobQuest(int jobId, String requestId) throws Exception {
        SessionGens gens = service.onPlayerSession(PLAYER, WORLD);
        List<LifeCompanionUiService.OutboundFrame> switched = service.handleC2S(PLAYER, WORLD,
                LifeWireCodec.encode(LifeWireCodec.SwitchMainJobs.free(
                        gens.sessionGen(), gens.worldTransitionGen(), requestId, 0L,
                        DAY, List.of(jobId))));
        assertEquals(1, ((LifeWireCodec.ActionResult) LifeWireCodec.decode(
                switched.get(0).frame())).outcome());
        assertTrue(service.openUi(PLAYER).success());
        assertEquals(jobId, queryLong("SELECT job_id FROM life_daily_quests WHERE player_uuid='"
                + PLAYER + "' AND day_key='" + DAY + "' AND slot=0"));
    }

    @Test
    void vanillaFishingSameCastResendGrantsNothingWithoutQuestSet() throws Exception {
        String castId = "00000000-0000-4000-8000-000000000099";
        ActivityRecordResult result = service.recordVanillaFishingActivity(
                PLAYER, WORLD.toString(), castId, T0);
        assertAccepted(result, NO_RUNE);
        assertEquals("fishing:cast:v1:1:36/" + castId, result.canonicalParentId());
        assertParent(result, 2, "fish_vanilla_catch", 1);
        // Non-main (B-284): base 18 XP halved to 9; coin unchanged.
        assertEquals(9L, totalXp(PLAYER, 2));
        assertEquals(1_200L, outboxValue(result, "gross_minor"));
        assertEquals(1_200L, outboxValue(result, "net_minor"));
        assertNoRuneReservation(result);
        assertEquals(1, outboxChanges.get());
        assertTrue(runeCalls.isEmpty());

        // Without a seeded quest set QUEST_PROGRESS stays reserved-unfinished, so
        // the resend reports MIXED_PARTIAL_BRANCHES (still: no second grant).
        ActivityRecordResult duplicate = service.recordVanillaFishingActivity(
                PLAYER, WORLD.toString(), castId, T0.plusSeconds(30));
        assertEquals(ActivityRecordStatus.MIXED_PARTIAL_BRANCHES, duplicate.status());
        assertEquals(result.canonicalParentId(), duplicate.canonicalParentId());
        assertEquals(1L, queryLong("SELECT COUNT(*) FROM life_activity_parents"));
        assertEquals(9L, totalXp(PLAYER, 2));
        assertEquals(1L, queryLong("SELECT COUNT(*) FROM life_payout_outbox"));
        assertEquals(1, outboxChanges.get());
        assertTrue(runeCalls.isEmpty());
    }

    @Test
    void craftingBasicTierGrantsFrozenAmountsAndRune() throws Exception {
        ActivityRecordResult result = service.recordCraftingActivity(
                PLAYER, "WOODEN_SWORD", WORLD.toString(), 1, T0);
        assertAccepted(result, WITH_RUNE);
        assertParent(result, 3, "craft_equipment_basic", 1);
        // Non-main (B-284): base 20 XP halved to 10; rune 10 * 30 / 100 = 3; coin unchanged.
        assertEquals(10L, totalXp(PLAYER, 3));
        assertEquals(1_500L, outboxValue(result, "gross_minor"));
        assertEquals(1_500L, outboxValue(result, "net_minor"));
        assertEquals(3L, reservedRuneXp(result));
        assertEquals(1, runeCalls.size());
        assertEquals("life_craft", runeCalls.get(0).sourceKey());
        assertEquals(3L, runeCalls.get(0).baseXp());
        assertTrue(runeCalls.get(0).operationId().startsWith("craft:" + PLAYER + ":"));
    }

    @Test
    void craftingMidTierScalesByCount() throws Exception {
        ActivityRecordResult result = service.recordCraftingActivity(
                PLAYER, "IRON_SWORD", WORLD.toString(), 2, T0);
        assertAccepted(result, WITH_RUNE);
        assertParent(result, 3, "craft_equipment_mid", 2);
        // Non-main (B-284): base 80 XP halved to 40; coin unchanged.
        assertEquals(40L, totalXp(PLAYER, 3));
        assertEquals(6_000L, outboxValue(result, "gross_minor"));
        assertEquals(6_000L, outboxValue(result, "net_minor"));
        // Rune follows gained XP: 40 * 30 / 100 = 12.
        assertEquals(12L, reservedRuneXp(result));
        assertEquals(1, runeCalls.size());
        assertEquals("life_craft", runeCalls.get(0).sourceKey());
        assertEquals(12L, runeCalls.get(0).baseXp());
    }

    @Test
    void craftingHighTierGrantsFrozenAmountsAndRune() throws Exception {
        ActivityRecordResult result = service.recordCraftingActivity(
                PLAYER, "DIAMOND_SWORD", WORLD.toString(), 1, T0);
        assertAccepted(result, WITH_RUNE);
        assertParent(result, 3, "craft_equipment_high", 1);
        // Non-main (B-284): base 65 XP halved/floored to 32 (carry 5,000); coin unchanged.
        assertEquals(32L, totalXp(PLAYER, 3));
        assertEquals(5_000L, outboxValue(result, "gross_minor"));
        assertEquals(5_000L, outboxValue(result, "net_minor"));
        // Rune follows gained XP: 32 * 30 / 100 = 9 (floored).
        assertEquals(9L, reservedRuneXp(result));
        assertEquals(1, runeCalls.size());
        assertEquals("life_craft", runeCalls.get(0).sourceKey());
        assertEquals(9L, runeCalls.get(0).baseXp());
    }

    @Test
    void craftingCountSixteenIsOneScaledEvent() throws Exception {
        ActivityRecordResult result = service.recordCraftingActivity(
                PLAYER, "WOODEN_AXE", WORLD.toString(), 16, T0);
        assertAccepted(result, WITH_RUNE);
        assertParent(result, 3, "craft_equipment_basic", 16);
        assertEquals(1L, queryLong("SELECT COUNT(*) FROM life_activity_parents"));
        // Non-main (B-284): base 320 XP halved to 160; rune 160 * 30 / 100 = 48; coin unchanged.
        assertEquals(160L, totalXp(PLAYER, 3));
        assertEquals(24_000L, outboxValue(result, "gross_minor"));
        assertEquals(24_000L, outboxValue(result, "net_minor"));
        assertEquals(48L, reservedRuneXp(result));
        assertEquals(1, runeCalls.size());
        assertEquals(48L, runeCalls.get(0).baseXp());
    }

    @Test
    void architectPlacementGrantsThreeCoinsTwoXpWithoutRune() throws Exception {
        ActivityRecordResult result = service.recordArchitectPlacementActivity(
                PLAYER, "OAK_PLANKS", WORLD.toString(), 10, 64, -3, T0);
        assertAccepted(result, NO_RUNE);
        assertParent(result, 5, "arch_modern_place", 1);
        // Non-main (B-284): base 5 XP halved/floored to 2 (carry 5,000); coin unchanged.
        assertEquals(2L, totalXp(PLAYER, 5));
        assertEquals(300L, outboxValue(result, "gross_minor"));
        assertEquals(300L, outboxValue(result, "net_minor"));
        assertNoRuneReservation(result);
        assertEquals(1, outboxChanges.get());
        assertTrue(runeCalls.isEmpty());
    }

    @Test
    void firstDiscoveryDuplicateDifferentChunkAndDifferentPlayer() throws Exception {
        String discoverySql = "SELECT COUNT(*) FROM life_first_discovery_chunks";
        ActivityRecordResult result = service.recordFirstDiscoveryActivity(PLAYER, WORLD, 3, -2, T0);
        assertAccepted(result, WITH_RUNE);
        assertParent(result, 6, "explore_chunk", 1);
        // Non-main (B-284): base 20 XP halved to 10; rune 10 * 30 / 100 = 3; coin unchanged.
        assertEquals(10L, totalXp(PLAYER, 6));
        assertEquals(1_500L, outboxValue(result, "gross_minor"));
        assertEquals(1_500L, outboxValue(result, "net_minor"));
        assertEquals(3L, reservedRuneXp(result));
        assertEquals(1L, queryLong(discoverySql));
        assertEquals(1, runeCalls.size());
        assertEquals("life_explore_chunk", runeCalls.get(0).sourceKey());
        assertEquals(3L, runeCalls.get(0).baseXp());
        assertTrue(runeCalls.get(0).operationId().startsWith(
                "explore_chunk:" + PLAYER + ":" + WORLD + ":3_-2"), runeCalls.get(0).operationId());

        // Same player + same chunk: DUPLICATE, no second grant, no new row.
        ActivityRecordResult duplicate = service.recordFirstDiscoveryActivity(
                PLAYER, WORLD, 3, -2, T0.plusSeconds(10));
        assertEquals(ActivityRecordStatus.DUPLICATE, duplicate.status());
        assertEquals(1L, queryLong("SELECT COUNT(*) FROM life_activity_parents"));
        assertEquals(1L, queryLong(discoverySql));
        assertEquals(10L, totalXp(PLAYER, 6));
        assertEquals(1, outboxChanges.get());
        assertEquals(1, runeCalls.size());

        // Same player, different chunk: a new discovery.
        ActivityRecordResult otherChunk = service.recordFirstDiscoveryActivity(
                PLAYER, WORLD, 4, -2, T0);
        assertEquals(ActivityRecordStatus.ACCEPTED, otherChunk.status());
        assertParent(otherChunk, 6, "explore_chunk", 1);
        assertEquals(2L, queryLong(discoverySql));
        assertEquals(20L, totalXp(PLAYER, 6));

        // Different player, same chunk as the first discovery: their own row/grant.
        ActivityRecordResult otherPlayer = service.recordFirstDiscoveryActivity(
                PLAYER2, WORLD, 3, -2, T0);
        assertEquals(ActivityRecordStatus.ACCEPTED, otherPlayer.status());
        assertParent(otherPlayer, 6, "explore_chunk", 1);
        assertEquals(3L, queryLong(discoverySql));
        assertEquals(10L, totalXp(PLAYER2, 6));
        assertEquals(3L, queryLong("SELECT COUNT(*) FROM life_activity_parents"));
        assertEquals(3, runeCalls.size());
        assertEquals(PLAYER2, runeCalls.get(2).playerId());
    }

    @Test
    void lootChestGrantsAndResendGrantsNothingWithoutQuestSet() throws Exception {
        ActivityRecordResult result = service.recordLootChestActivity(
                PLAYER, WORLD.toString(), 10, 64, -3, T0);
        assertAccepted(result, WITH_RUNE);
        assertParent(result, 6, "explore_loot_chest", 1);
        // Non-main (B-284): base 90 XP halved to 45; rune 45 * 30 / 100 floors to 13; coin unchanged.
        assertEquals(45L, totalXp(PLAYER, 6));
        assertEquals(7_000L, outboxValue(result, "gross_minor"));
        assertEquals(7_000L, outboxValue(result, "net_minor"));
        assertEquals(13L, reservedRuneXp(result));
        assertEquals(1, runeCalls.size());
        assertEquals("life_explore_chest", runeCalls.get(0).sourceKey());
        assertEquals(13L, runeCalls.get(0).baseXp());
        assertTrue(runeCalls.get(0).operationId().startsWith(
                "explore_chest:" + PLAYER + ":"), runeCalls.get(0).operationId());

        ActivityRecordResult duplicate = service.recordLootChestActivity(
                PLAYER, WORLD.toString(), 10, 64, -3, T0.plusSeconds(10));
        assertEquals(ActivityRecordStatus.MIXED_PARTIAL_BRANCHES, duplicate.status());
        assertEquals(1L, queryLong("SELECT COUNT(*) FROM life_activity_parents"));
        assertEquals(45L, totalXp(PLAYER, 6));
        assertEquals(1, outboxChanges.get());
        assertEquals(1, runeCalls.size());
    }

    @Test
    void brushGrantsAndResendGrantsNothingWithoutQuestSet() throws Exception {
        ActivityRecordResult result = service.recordBrushActivity(
                PLAYER, WORLD.toString(), 10, 64, -3, T0);
        assertAccepted(result, WITH_RUNE);
        assertParent(result, 6, "explore_brush", 1);
        // Non-main (B-284): base 40 XP halved to 20; rune 20 * 30 / 100 = 6; coin unchanged.
        assertEquals(20L, totalXp(PLAYER, 6));
        assertEquals(3_000L, outboxValue(result, "gross_minor"));
        assertEquals(3_000L, outboxValue(result, "net_minor"));
        assertEquals(6L, reservedRuneXp(result));
        assertEquals(1, runeCalls.size());
        assertEquals("life_explore_brush", runeCalls.get(0).sourceKey());
        assertEquals(6L, runeCalls.get(0).baseXp());

        ActivityRecordResult duplicate = service.recordBrushActivity(
                PLAYER, WORLD.toString(), 10, 64, -3, T0.plusSeconds(10));
        assertEquals(ActivityRecordStatus.MIXED_PARTIAL_BRANCHES, duplicate.status());
        assertEquals(1L, queryLong("SELECT COUNT(*) FROM life_activity_parents"));
        assertEquals(20L, totalXp(PLAYER, 6));
        assertEquals(1, outboxChanges.get());
        assertEquals(1, runeCalls.size());
    }

    @Test
    void vanillaFishingSameCastResendIsDuplicateWithSeededQuest() throws Exception {
        seedMainJobQuest(2, "sw-fish-dup");
        String castId = "00000000-0000-4000-8000-000000000098";
        ActivityRecordResult result = service.recordVanillaFishingActivity(
                PLAYER, WORLD.toString(), castId, T0);
        assertEquals(ActivityRecordStatus.ACCEPTED, result.status());
        assertEquals("fishing:cast:v1:1:36/" + castId, result.canonicalParentId());
        assertEquals(BranchState.COMPLETED,
                result.branchOutcomes().get(RewardBranch.QUEST_PROGRESS).state());
        // Main-job Lv1: 18 XP * 120% floors to 21 gained; 1200 minor * 120% = 1440.
        assertEquals(21L, totalXp(PLAYER, 2));
        assertEquals(1_440L, outboxValue(result, "gross_minor"));
        assertEquals(1_440L, outboxValue(result, "net_minor"));
        int changesAfterFirst = outboxChanges.get();

        ActivityRecordResult duplicate = service.recordVanillaFishingActivity(
                PLAYER, WORLD.toString(), castId, T0.plusSeconds(30));
        assertEquals(ActivityRecordStatus.DUPLICATE, duplicate.status());
        assertEquals(1L, queryLong("SELECT COUNT(*) FROM life_activity_parents"));
        assertEquals(21L, totalXp(PLAYER, 2));
        assertEquals(changesAfterFirst, outboxChanges.get());
        assertTrue(runeCalls.isEmpty());
    }

    // ---------- B-245b Slice 4: FuguFishing external custom catches ----------

    @Test
    void externalFishingCommonGrantsTwelveCoinsAndNineXpWithoutRune() throws Exception {
        // Non-main (B-284): tier XP 18 halved to 9; coin unchanged.
        assertSingleExternalFishingCatch("fish_species_common", "test_common", "COMMON",
                "000000000301", 1_200L, 9L);
    }

    @Test
    void externalFishingUncommonGrantsFrozenTierAmounts() throws Exception {
        assertSingleExternalFishingCatch("fish_species_uncommon", "test_uncommon", "UNCOMMON",
                "000000000302", 2_500L, 19L);
    }

    @Test
    void externalFishingRareGrantsFrozenTierAmounts() throws Exception {
        assertSingleExternalFishingCatch("fish_species_rare", "test_rare", "RARE",
                "000000000303", 5_500L, 41L);
    }

    @Test
    void externalFishingEpicGrantsFrozenTierAmounts() throws Exception {
        assertSingleExternalFishingCatch("fish_species_epic", "test_epic", "EPIC",
                "000000000304", 10_000L, 75L);
    }

    @Test
    void externalFishingLegendaryGrantsFrozenTierAmounts() throws Exception {
        assertSingleExternalFishingCatch("fish_species_legendary", "test_legendary", "LEGENDARY",
                "000000000305", 18_000L, 110L);
    }

    @Test
    void externalFishingResendGrantsNothingAndQueriesDelegate() throws Exception {
        UUID castUuid = UUID.fromString("00000000-0000-4000-8000-000000000306");
        LifeSkillService.LifeActivityEvent event = fishingEvent(castUuid,
                "fish_species_common", "test_common", "COMMON", T0);
        // Queries delegate to the internal activity service (fresh Lv1 profile).
        assertEquals(1, service.externalSkillService().getJobLevel(
                PLAYER, LifeSkillService.LifeJobKey.ANGLER));
        assertEquals(1, service.externalSkillService().getJobLevel(
                PLAYER, LifeSkillService.LifeJobKey.MINER));
        assertTrue(service.externalSkillService().getMainJobs(PLAYER).isEmpty());
        assertTrue(!service.externalSkillService().isMainJob(
                PLAYER, LifeSkillService.LifeJobKey.ANGLER));

        ActivityRecordResult result = service.recordExternalActivity(event);
        assertAccepted(result, NO_RUNE);
        assertEquals("fishing:cast:v1:1:36/" + castUuid, result.canonicalParentId());
        assertParent(result, 2, "fish_species_common", 1);
        assertEquals(9L, totalXp(PLAYER, 2));
        assertEquals(1_200L, outboxValue(result, "gross_minor"));
        assertEquals(1_200L, outboxValue(result, "net_minor"));
        assertNoRuneReservation(result);
        assertEquals(1, outboxChanges.get());
        assertTrue(runeCalls.isEmpty());
        // Non-main (B-284): base 18 XP halved to 9.
        assertEquals(9L, service.externalSkillService().getProfile(PLAYER)
                .totalXp().get(LifeSkillService.LifeJobKey.ANGLER).longValue());

        // Deterministic resend through the provider: without a seeded quest
        // set QUEST_PROGRESS stays reserved-unfinished, so the resend
        // reports MIXED_PARTIAL_BRANCHES (still: no second grant, no new
        // outbox callback, no rune SPI call).
        ActivityRecordResult resend = service.externalSkillService().recordActivity(event);
        assertEquals(ActivityRecordStatus.MIXED_PARTIAL_BRANCHES, resend.status());
        assertEquals(result.canonicalParentId(), resend.canonicalParentId());
        assertEquals(1L, queryLong("SELECT COUNT(*) FROM life_activity_parents"));
        assertEquals(1L, queryLong("SELECT COUNT(*) FROM life_payout_outbox"));
        assertEquals(9L, totalXp(PLAYER, 2));
        assertEquals(1, outboxChanges.get());
        assertTrue(runeCalls.isEmpty());
    }

    @Test
    void vanillaThenExternalSameCastGrantsOnlyOnce() throws Exception {
        String castId = "00000000-0000-4000-8000-000000000308";
        ActivityRecordResult vanilla = service.recordVanillaFishingActivity(
                PLAYER, WORLD.toString(), castId, T0);
        assertAccepted(vanilla, NO_RUNE);
        assertEquals("fishing:cast:v1:1:36/" + castId, vanilla.canonicalParentId());
        assertEquals(1, outboxChanges.get());

        // The shared fishing:cast parent means the custom-catch recording
        // for the same cast can never grant a second time.
        ActivityRecordResult external = service.externalSkillService().recordActivity(
                fishingEvent(UUID.fromString(castId), "fish_species_common",
                        "test_common", "COMMON", T0.plusSeconds(5)));
        assertTrue(external.status() != ActivityRecordStatus.ACCEPTED,
                "same-cast cross-source resend must not be accepted: " + external.status());
        assertEquals(vanilla.canonicalParentId(), external.canonicalParentId());
        assertEquals(1L, queryLong("SELECT COUNT(*) FROM life_activity_parents"));
        assertEquals(1L, queryLong("SELECT COUNT(*) FROM life_payout_outbox"));
        assertEquals(9L, totalXp(PLAYER, 2));
        assertEquals(1, outboxChanges.get());
        assertTrue(runeCalls.isEmpty());
    }

    @Test
    void externalBackfillUnknownParentIsRejectedWithoutOutboxCallback() throws Exception {
        UUID castUuid = UUID.fromString("00000000-0000-4000-8000-000000000309");
        LifeSkillService.CanonicalParentId parent =
                new LifeSkillService.CanonicalParentId("fishing", "cast",
                        List.of(castUuid.toString()));
        String digest = LedgerSqlSupport.sha256Hex("fishing:catch:v1:" + PLAYER
                + ":unknown:COMMON:" + castUuid);
        LifeSkillService.BackfillRequest request = new LifeSkillService.BackfillRequest(
                "fugu_fishing", parent, Set.of(RewardBranch.QUEST_PROGRESS), PLAYER, digest);

        ActivityRecordResult viaProvider =
                service.externalSkillService().backfillReservedBranches(request);
        assertEquals(ActivityRecordStatus.REJECTED, viaProvider.status());
        ActivityRecordResult direct = service.backfillExternalBranches(request);
        assertEquals(ActivityRecordStatus.REJECTED, direct.status());
        assertEquals(0, outboxChanges.get());
        assertEquals(0L, queryLong("SELECT COUNT(*) FROM life_activity_parents"));
        assertTrue(runeCalls.isEmpty());

        assertThrows(NullPointerException.class, () -> service.recordExternalActivity(null));
        assertThrows(NullPointerException.class, () -> service.backfillExternalBranches(null));
        assertThrows(NullPointerException.class,
                () -> service.externalSkillService().recordActivity(null));
        assertThrows(NullPointerException.class,
                () -> service.externalSkillService().backfillReservedBranches(null));
    }

    @Test
    void lootChestResendIsDuplicateWithSeededQuest() throws Exception {
        seedMainJobQuest(6, "sw-loot-dup");
        ActivityRecordResult result = service.recordLootChestActivity(
                PLAYER, WORLD.toString(), 20, 64, 5, T0);
        assertEquals(ActivityRecordStatus.ACCEPTED, result.status());
        assertEquals(BranchState.COMPLETED,
                result.branchOutcomes().get(RewardBranch.QUEST_PROGRESS).state());
        // Main-job Lv1: 90 XP * 120% = 108 gained, rune reserve 108 * 30 / 100 = 32.
        assertEquals(108L, totalXp(PLAYER, 6));
        assertEquals(8_400L, outboxValue(result, "gross_minor"));
        assertEquals(32L, reservedRuneXp(result));
        assertEquals(1, runeCalls.size());
        assertEquals("life_explore_chest", runeCalls.get(0).sourceKey());
        assertEquals(32L, runeCalls.get(0).baseXp());
        int changesAfterFirst = outboxChanges.get();

        ActivityRecordResult duplicate = service.recordLootChestActivity(
                PLAYER, WORLD.toString(), 20, 64, 5, T0.plusSeconds(10));
        assertEquals(ActivityRecordStatus.DUPLICATE, duplicate.status());
        assertEquals(1L, queryLong("SELECT COUNT(*) FROM life_activity_parents"));
        assertEquals(108L, totalXp(PLAYER, 6));
        assertEquals(changesAfterFirst, outboxChanges.get());
        assertEquals(1, runeCalls.size());
    }

    @Test
    void brushResendIsDuplicateWithSeededQuest() throws Exception {
        seedMainJobQuest(6, "sw-brush-dup");
        ActivityRecordResult result = service.recordBrushActivity(
                PLAYER, WORLD.toString(), 20, 64, 5, T0);
        assertEquals(ActivityRecordStatus.ACCEPTED, result.status());
        assertEquals(BranchState.COMPLETED,
                result.branchOutcomes().get(RewardBranch.QUEST_PROGRESS).state());
        // Main-job Lv1: 40 XP * 120% = 48 gained, rune reserve 48 * 30 / 100 = 14.
        assertEquals(48L, totalXp(PLAYER, 6));
        assertEquals(3_600L, outboxValue(result, "gross_minor"));
        assertEquals(14L, reservedRuneXp(result));
        assertEquals(1, runeCalls.size());
        assertEquals("life_explore_brush", runeCalls.get(0).sourceKey());
        assertEquals(14L, runeCalls.get(0).baseXp());
        int changesAfterFirst = outboxChanges.get();

        ActivityRecordResult duplicate = service.recordBrushActivity(
                PLAYER, WORLD.toString(), 20, 64, 5, T0.plusSeconds(10));
        assertEquals(ActivityRecordStatus.DUPLICATE, duplicate.status());
        assertEquals(1L, queryLong("SELECT COUNT(*) FROM life_activity_parents"));
        assertEquals(48L, totalXp(PLAYER, 6));
        assertEquals(changesAfterFirst, outboxChanges.get());
        assertEquals(1, runeCalls.size());
    }

    @Test
    void invalidInputsAreRejectedWithoutDbWrites() throws Exception {
        String world = WORLD.toString();
        // Crop / log materials.
        assertThrows(IllegalArgumentException.class, () -> service.recordCropHarvestActivity(
                PLAYER, "OAK_LOG", world, 1, 2, 3, T0));
        assertThrows(IllegalArgumentException.class, () -> service.recordCropHarvestActivity(
                PLAYER, "MELON_STEM", world, 1, 2, 3, T0));
        assertThrows(IllegalArgumentException.class, () -> service.recordCropHarvestActivity(
                PLAYER, null, world, 1, 2, 3, T0));
        assertThrows(IllegalArgumentException.class, () -> service.recordLogBreakActivity(
                PLAYER, "WHEAT", world, 1, 2, 3, T0));
        assertThrows(IllegalArgumentException.class, () -> service.recordLogBreakActivity(
                PLAYER, "STONE", world, 1, 2, 3, T0));
        assertThrows(IllegalArgumentException.class, () -> service.recordLogBreakActivity(
                PLAYER, null, world, 1, 2, 3, T0));
        // Livestock kind / entity.
        String entity = "00000000-0000-4000-8000-000000000201";
        assertThrows(IllegalArgumentException.class, () -> service.recordLivestockActivity(
                PLAYER, "feed", world, entity, T0));
        assertThrows(IllegalArgumentException.class, () -> service.recordLivestockActivity(
                PLAYER, "", world, entity, T0));
        assertThrows(IllegalArgumentException.class, () -> service.recordLivestockActivity(
                PLAYER, null, world, entity, T0));
        assertThrows(IllegalArgumentException.class, () -> service.recordLivestockActivity(
                PLAYER, "breed", world, "   ", T0));
        assertThrows(NullPointerException.class, () -> service.recordLivestockActivity(
                PLAYER, "breed", world, null, T0));
        // Fishing cast id.
        assertThrows(IllegalArgumentException.class, () -> service.recordVanillaFishingActivity(
                PLAYER, world, "  ", T0));
        assertThrows(NullPointerException.class, () -> service.recordVanillaFishingActivity(
                PLAYER, world, null, T0));
        // Crafting material / count.
        assertThrows(IllegalArgumentException.class, () -> service.recordCraftingActivity(
                PLAYER, "IRON_INGOT", world, 1, T0));
        assertThrows(IllegalArgumentException.class, () -> service.recordCraftingActivity(
                PLAYER, "OAK_PLANKS", world, 1, T0));
        assertThrows(IllegalArgumentException.class, () -> service.recordCraftingActivity(
                PLAYER, null, world, 1, T0));
        assertThrows(IllegalArgumentException.class, () -> service.recordCraftingActivity(
                PLAYER, "DIAMOND_SWORD", world, 0, T0));
        assertThrows(IllegalArgumentException.class, () -> service.recordCraftingActivity(
                PLAYER, "DIAMOND_SWORD", world, 17, T0));
        assertThrows(IllegalArgumentException.class, () -> service.recordCraftingActivity(
                PLAYER, "DIAMOND_SWORD", world, -1, T0));
        // Architect materials.
        for (String bad : new String[] {"OAK_LOG", "IRON_BLOCK", "CHEST", "DIRT"}) {
            assertThrows(IllegalArgumentException.class,
                    () -> service.recordArchitectPlacementActivity(PLAYER, bad, world, 1, 2, 3, T0),
                    bad);
        }
        assertThrows(IllegalArgumentException.class, () -> service.recordArchitectPlacementActivity(
                PLAYER, null, world, 1, 2, 3, T0));
        // Required-object nulls are NullPointerException.
        assertThrows(NullPointerException.class, () -> service.recordCropHarvestActivity(
                null, "WHEAT", world, 1, 2, 3, T0));
        assertThrows(NullPointerException.class, () -> service.recordCropHarvestActivity(
                PLAYER, "WHEAT", null, 1, 2, 3, T0));
        assertThrows(NullPointerException.class, () -> service.recordCropHarvestActivity(
                PLAYER, "WHEAT", world, 1, 2, 3, null));
        assertThrows(NullPointerException.class, () -> service.recordCraftingActivity(
                PLAYER, "IRON_SWORD", world, 1, null));
        assertThrows(NullPointerException.class, () -> service.recordFirstDiscoveryActivity(
                null, WORLD, 0, 0, T0));
        assertThrows(NullPointerException.class, () -> service.recordFirstDiscoveryActivity(
                PLAYER, null, 0, 0, T0));
        assertThrows(NullPointerException.class, () -> service.recordFirstDiscoveryActivity(
                PLAYER, WORLD, 0, 0, null));
        assertThrows(NullPointerException.class, () -> service.recordLootChestActivity(
                null, world, 1, 2, 3, T0));
        assertThrows(NullPointerException.class, () -> service.recordBrushActivity(
                PLAYER, world, 1, 2, 3, null));

        assertEquals(0L, queryLong("SELECT COUNT(*) FROM life_activity_parents"));
        assertEquals(0L, queryLong("SELECT COUNT(*) FROM life_payout_outbox"));
        assertEquals(0L, queryLong("SELECT COUNT(*) FROM life_first_discovery_chunks"));
        assertEquals(0, outboxChanges.get());
        assertTrue(runeCalls.isEmpty());
    }

    private void assertNoActivityDbWrites() throws Exception {
        assertEquals(0L, queryLong("SELECT COUNT(*) FROM life_activity_parents"));
        assertEquals(0L, queryLong("SELECT COUNT(*) FROM life_payout_outbox"));
        assertEquals(0L, queryLong("SELECT COUNT(*) FROM life_first_discovery_chunks"));
        assertEquals(0, outboxChanges.get());
        assertTrue(runeCalls.isEmpty());
    }

    @Test
    void cropStemLogBreaksAreRejectedWithoutDbWrites() throws Exception {
        String world = WORLD.toString();
        // Melon/pumpkin (and attached) stems and the big dripleaf stem end in
        // _STEM but are crop stems, not rewardable logs.
        for (String stem : new String[] {
                "MELON_STEM", "PUMPKIN_STEM", "ATTACHED_MELON_STEM",
                "ATTACHED_PUMPKIN_STEM", "BIG_DRIPLEAF_STEM"}) {
            assertThrows(IllegalArgumentException.class, () -> service.recordLogBreakActivity(
                    PLAYER, stem, world, 1, 2, 3, T0), stem);
        }
        assertNoActivityDbWrites();
    }

    @Test
    void blankWorldIdIsRejectedByEveryStringWorldRecordingMethod() throws Exception {
        String blank = "   ";
        String entity = "00000000-0000-4000-8000-000000000201";
        String castId = "00000000-0000-4000-8000-000000000202";
        // A blank worldId fails CanonicalParentId component validation
        // (^[A-Za-z0-9._-]{1,64}$) before any DB write, in every method that
        // takes a String worldId and carries it in the parent; since
        // Slice 4 the vanilla fishing parent carries only the castId, so
        // recordVanillaFishingActivity rejects a blank worldId explicitly
        // (it stays part of the deterministic evidence digest).
        // recordFirstDiscoveryActivity takes a UUID world instead, so it
        // cannot receive a blank world id.
        assertThrows(IllegalArgumentException.class, () -> service.recordCropHarvestActivity(
                PLAYER, "WHEAT", blank, 1, 2, 3, T0));
        assertThrows(IllegalArgumentException.class, () -> service.recordLogBreakActivity(
                PLAYER, "OAK_LOG", blank, 1, 2, 3, T0));
        assertThrows(IllegalArgumentException.class, () -> service.recordBambooBreakActivity(
                PLAYER, blank, 1, 2, 3, T0));
        assertThrows(IllegalArgumentException.class, () -> service.recordLivestockActivity(
                PLAYER, "breed", blank, entity, T0));
        assertThrows(IllegalArgumentException.class, () -> service.recordVanillaFishingActivity(
                PLAYER, blank, castId, T0));
        assertThrows(IllegalArgumentException.class, () -> service.recordCraftingActivity(
                PLAYER, "WOODEN_SWORD", blank, 1, T0));
        assertThrows(IllegalArgumentException.class, () -> service.recordArchitectPlacementActivity(
                PLAYER, "OAK_PLANKS", blank, 1, 2, 3, T0));
        assertThrows(IllegalArgumentException.class, () -> service.recordLootChestActivity(
                PLAYER, blank, 1, 2, 3, T0));
        assertThrows(IllegalArgumentException.class, () -> service.recordBrushActivity(
                PLAYER, blank, 1, 2, 3, T0));
        assertNoActivityDbWrites();
    }

    @Test
    void vanillaFishingCastIdContainingColonIsRejectedWithoutDbWrites() throws Exception {
        // ':' is outside the CanonicalParentId component alphabet, so a
        // castId containing it is rejected before any DB write.
        assertThrows(IllegalArgumentException.class, () -> service.recordVanillaFishingActivity(
                PLAYER, WORLD.toString(), "cast:123", T0));
        assertNoActivityDbWrites();
    }

    @Test
    void nullArgumentsForBambooArchitectLootAndBrushAreRejected() throws Exception {
        String world = WORLD.toString();
        // Representative nulls (player / worldId / completedAt) per method;
        // required-object nulls surface as NullPointerException.
        assertThrows(NullPointerException.class, () -> service.recordBambooBreakActivity(
                null, world, 1, 2, 3, T0));
        assertThrows(NullPointerException.class, () -> service.recordBambooBreakActivity(
                PLAYER, null, 1, 2, 3, T0));
        assertThrows(NullPointerException.class, () -> service.recordBambooBreakActivity(
                PLAYER, world, 1, 2, 3, null));
        assertThrows(NullPointerException.class, () -> service.recordArchitectPlacementActivity(
                null, "OAK_PLANKS", world, 1, 2, 3, T0));
        assertThrows(NullPointerException.class, () -> service.recordArchitectPlacementActivity(
                PLAYER, "OAK_PLANKS", null, 1, 2, 3, T0));
        assertThrows(NullPointerException.class, () -> service.recordArchitectPlacementActivity(
                PLAYER, "OAK_PLANKS", world, 1, 2, 3, null));
        assertThrows(NullPointerException.class, () -> service.recordLootChestActivity(
                PLAYER, null, 1, 2, 3, T0));
        assertThrows(NullPointerException.class, () -> service.recordLootChestActivity(
                PLAYER, world, 1, 2, 3, null));
        assertThrows(NullPointerException.class, () -> service.recordBrushActivity(
                null, world, 1, 2, 3, T0));
        assertThrows(NullPointerException.class, () -> service.recordBrushActivity(
                PLAYER, null, 1, 2, 3, T0));
        assertNoActivityDbWrites();
    }

    @Test
    void cropHarvestAdvancesHarvesterQuestSlot() throws Exception {
        SessionGens gens = service.onPlayerSession(PLAYER, WORLD);
        // Freeze HARVESTER_CHEF as initial main BEFORE the first seed so slot 0 is a chef quest.
        List<LifeCompanionUiService.OutboundFrame> switched = service.handleC2S(PLAYER, WORLD,
                LifeWireCodec.encode(LifeWireCodec.SwitchMainJobs.free(
                        gens.sessionGen(), gens.worldTransitionGen(), "sw-crop", 0L,
                        DAY, List.of(1))));
        assertEquals(1, ((LifeWireCodec.ActionResult) LifeWireCodec.decode(
                switched.get(0).frame())).outcome());
        assertTrue(service.openUi(PLAYER).success());
        assertEquals(1L, queryLong("SELECT job_id FROM life_daily_quests WHERE player_uuid='"
                + PLAYER + "' AND day_key='" + DAY + "' AND slot=0"));
        long before = queryLong("SELECT progress FROM life_daily_quests WHERE player_uuid='"
                + PLAYER + "' AND day_key='" + DAY + "' AND slot=0");

        ActivityRecordResult result = service.recordCropHarvestActivity(
                PLAYER, "WHEAT", WORLD.toString(), 10, 64, -3, T0);
        assertEquals(ActivityRecordStatus.ACCEPTED, result.status());
        assertEquals(BranchState.COMPLETED,
                result.branchOutcomes().get(RewardBranch.QUEST_PROGRESS).state());
        assertEquals(before + 1, queryLong(
                "SELECT progress FROM life_daily_quests WHERE player_uuid='" + PLAYER
                        + "' AND day_key='" + DAY + "' AND slot=0"));
    }

    @Test
    void closedServiceRejectsOtherJobsRecordings() {
        service.close();
        assertThrows(IllegalStateException.class, () -> service.recordCropHarvestActivity(
                PLAYER, "WHEAT", WORLD.toString(), 1, 2, 3, T0));
        assertThrows(IllegalStateException.class, () -> service.recordFirstDiscoveryActivity(
                PLAYER, WORLD, 0, 0, T0));
        // Slice 4: the external SPI entry points are closed-gated too.
        assertThrows(IllegalStateException.class, () -> service.recordExternalActivity(
                fishingEvent(UUID.fromString("00000000-0000-4000-8000-000000000310"),
                        "fish_species_common", "test_common", "COMMON", T0)));
        assertThrows(IllegalStateException.class, () -> service.backfillExternalBranches(
                new LifeSkillService.BackfillRequest("fugu_fishing",
                        new LifeSkillService.CanonicalParentId("fishing", "cast",
                                List.of("00000000-0000-4000-8000-000000000310")),
                        Set.of(RewardBranch.QUEST_PROGRESS), PLAYER, "0".repeat(64))));
        // Slice 4 patrol fix: the external SPI fails closed after close
        // (0 = no bonus, no exception), unlike the internal Lv1 default.
        assertEquals(0, service.externalSkillService().getJobLevel(
                PLAYER, LifeSkillService.LifeJobKey.ANGLER));
    }
}
