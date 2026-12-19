package dev.fugu.life.companion;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import dev.fugu.api.combat.LifeRuneXpSpi;
import dev.fugu.api.skill.LifeSkillService.ActivityRecordResult;
import dev.fugu.api.skill.LifeSkillService.ActivityRecordStatus;
import dev.fugu.api.skill.LifeSkillService.BranchState;
import dev.fugu.api.skill.LifeSkillService.RewardBranch;
import dev.fugu.life.core.LifeWireCodec;
import dev.fugu.life.ledger.LifeClock;

/**
 * B-245b Slice 2B: {@code recordSmeltingActivity} / {@code recordBrewingActivity}
 * end-to-end through the shared engine (job XP, payout outbox, 30% life-rune
 * XP, quest progress, invalid input rejection without DB writes).
 */
class LifeContainerActivityTest {

    @TempDir
    Path tempDir;

    private static final UUID PLAYER = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID WORLD = UUID.fromString("00000000-0000-4000-8000-000000000010");
    private static final String DAY = "2026-12-13";
    private static final Instant T0 = Instant.parse("2026-12-13T10:00:00+09:00");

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

    private String outboxSql(String column) {
        return "SELECT " + column + " FROM life_payout_outbox WHERE player_uuid='" + PLAYER
                + "' AND payout_kind='LIFE_PAY'";
    }

    @Test
    void smeltingCountOneGrantsXpOutboxAndRuneXp() throws Exception {
        ActivityRecordResult result = service.recordSmeltingActivity(
                PLAYER, "RAW_IRON", WORLD.toString(), 10, 64, -3, 1, T0);
        assertEquals(ActivityRecordStatus.ACCEPTED, result.status());
        assertEquals(1L, queryLong("SELECT COUNT(*) FROM life_activity_parents"));
        assertEquals(0L, queryLong("SELECT job_id FROM life_activity_parents"));
        assertEquals("miner_smelt", queryString("SELECT action_key FROM life_activity_parents"));
        assertEquals(1L, queryLong("SELECT count FROM life_activity_parents"));
        // Non-main MINER Lv1 (B-284): base 8 XP halved to 4 XP (no mains set without openUi); coin unchanged.
        assertEquals(4L, queryLong("SELECT total_xp FROM life_job_progress "
                + "WHERE player_uuid='" + PLAYER + "' AND job_id=0"));
        assertEquals(1L, queryLong("SELECT COUNT(*) FROM life_payout_outbox "
                + "WHERE player_uuid='" + PLAYER + "' AND payout_kind='LIFE_PAY'"));
        assertEquals(600L, queryLong(outboxSql("gross_minor")));
        assertEquals(600L, queryLong(outboxSql("net_minor")));
        assertEquals(0L, queryLong(outboxSql("treasury_minor")));
        assertEquals(BranchState.COMPLETED,
                result.branchOutcomes().get(RewardBranch.JOB_XP).state());
        assertEquals(BranchState.COMPLETED,
                result.branchOutcomes().get(RewardBranch.COIN_PAYOUT).state());
        assertEquals(BranchState.COMPLETED,
                result.branchOutcomes().get(RewardBranch.RUNE_XP).state());
        // Rune reserve follows gained XP: 4 * 30 / 100 floors to 1.
        assertEquals(1L, queryLong(
                "SELECT reserved_rune_xp FROM life_activity_branch_reservations "
                        + "WHERE reward_branch='RUNE_XP'"));
        assertEquals(1, outboxChanges.get());
        assertEquals(1, runeCalls.size());
        RuneCall call = runeCalls.get(0);
        assertEquals(PLAYER, call.playerId());
        assertEquals(1L, call.baseXp());
        assertEquals("life_smelt", call.sourceKey());
        assertTrue(call.operationId().startsWith("smelt:" + PLAYER + ":"),
                call.operationId());
    }

    @Test
    void smeltingCountTenIsOneEventWithScaledRewards() throws Exception {
        ActivityRecordResult result = service.recordSmeltingActivity(
                PLAYER, "RAW_IRON", WORLD.toString(), 10, 64, -3, 10, T0);
        assertEquals(ActivityRecordStatus.ACCEPTED, result.status());
        assertEquals(1L, queryLong("SELECT COUNT(*) FROM life_activity_parents"));
        assertEquals(10L, queryLong("SELECT count FROM life_activity_parents"));
        // Non-main (B-284): base 80 XP halved to 40 XP; coin 6000 unchanged.
        assertEquals(40L, queryLong("SELECT total_xp FROM life_job_progress "
                + "WHERE player_uuid='" + PLAYER + "' AND job_id=0"));
        assertEquals(1L, queryLong("SELECT COUNT(*) FROM life_payout_outbox "
                + "WHERE player_uuid='" + PLAYER + "' AND payout_kind='LIFE_PAY'"));
        assertEquals(6000L, queryLong(outboxSql("gross_minor")));
        assertEquals(6000L, queryLong(outboxSql("net_minor")));
        assertEquals(0L, queryLong(outboxSql("treasury_minor")));
        assertEquals(1, outboxChanges.get());
        assertEquals(1, runeCalls.size());
        // Rune follows gained XP: 40 * 30 / 100 = 12.
        assertEquals(12L, runeCalls.get(0).baseXp());
        assertEquals("life_smelt", runeCalls.get(0).sourceKey());
    }

    @Test
    void brewingCountOneGrantsXpOutboxAndRuneXp() throws Exception {
        ActivityRecordResult result = service.recordBrewingActivity(
                PLAYER, WORLD.toString(), 10, 64, -3, 1, T0);
        assertEquals(ActivityRecordStatus.ACCEPTED, result.status());
        assertEquals(1L, queryLong("SELECT COUNT(*) FROM life_activity_parents"));
        assertEquals(4L, queryLong("SELECT job_id FROM life_activity_parents"));
        assertEquals("alch_brew", queryString("SELECT action_key FROM life_activity_parents"));
        assertEquals(1L, queryLong("SELECT count FROM life_activity_parents"));
        // Non-main (B-284): base 24 XP halved to 12 XP; coin 1800 unchanged.
        assertEquals(12L, queryLong("SELECT total_xp FROM life_job_progress "
                + "WHERE player_uuid='" + PLAYER + "' AND job_id=4"));
        assertEquals(1L, queryLong("SELECT COUNT(*) FROM life_payout_outbox "
                + "WHERE player_uuid='" + PLAYER + "' AND payout_kind='LIFE_PAY'"));
        assertEquals(1800L, queryLong(outboxSql("gross_minor")));
        assertEquals(1800L, queryLong(outboxSql("net_minor")));
        assertEquals(0L, queryLong(outboxSql("treasury_minor")));
        assertEquals(BranchState.COMPLETED,
                result.branchOutcomes().get(RewardBranch.JOB_XP).state());
        assertEquals(BranchState.COMPLETED,
                result.branchOutcomes().get(RewardBranch.COIN_PAYOUT).state());
        assertEquals(BranchState.COMPLETED,
                result.branchOutcomes().get(RewardBranch.RUNE_XP).state());
        assertEquals(1, outboxChanges.get());
        assertEquals(1, runeCalls.size());
        RuneCall call = runeCalls.get(0);
        assertEquals(PLAYER, call.playerId());
        // Rune follows gained XP: 12 * 30 / 100 = 3 (floored).
        assertEquals(3L, call.baseXp());
        assertEquals("life_brew", call.sourceKey());
        assertTrue(call.operationId().startsWith("brew:" + PLAYER + ":"),
                call.operationId());
    }

    @Test
    void invalidInputsAreRejectedWithoutDbWrites() throws Exception {
        // Ineligible smelt materials (incl. null) are IllegalArgumentException.
        assertThrows(IllegalArgumentException.class, () -> service.recordSmeltingActivity(
                PLAYER, "IRON_INGOT", WORLD.toString(), 1, 2, 3, 1, T0));
        assertThrows(IllegalArgumentException.class, () -> service.recordSmeltingActivity(
                PLAYER, "OAK_LOG", WORLD.toString(), 1, 2, 3, 1, T0));
        assertThrows(IllegalArgumentException.class, () -> service.recordSmeltingActivity(
                PLAYER, null, WORLD.toString(), 1, 2, 3, 1, T0));
        // Smelt count must be 1..64.
        assertThrows(IllegalArgumentException.class, () -> service.recordSmeltingActivity(
                PLAYER, "RAW_IRON", WORLD.toString(), 1, 2, 3, 0, T0));
        assertThrows(IllegalArgumentException.class, () -> service.recordSmeltingActivity(
                PLAYER, "RAW_IRON", WORLD.toString(), 1, 2, 3, 65, T0));
        // Brew count must be 1..3.
        assertThrows(IllegalArgumentException.class, () -> service.recordBrewingActivity(
                PLAYER, WORLD.toString(), 1, 2, 3, 0, T0));
        assertThrows(IllegalArgumentException.class, () -> service.recordBrewingActivity(
                PLAYER, WORLD.toString(), 1, 2, 3, 4, T0));
        // Null player/world/completedAt are NullPointerException for both.
        assertThrows(NullPointerException.class, () -> service.recordSmeltingActivity(
                null, "RAW_IRON", WORLD.toString(), 1, 2, 3, 1, T0));
        assertThrows(NullPointerException.class, () -> service.recordSmeltingActivity(
                PLAYER, "RAW_IRON", null, 1, 2, 3, 1, T0));
        assertThrows(NullPointerException.class, () -> service.recordSmeltingActivity(
                PLAYER, "RAW_IRON", WORLD.toString(), 1, 2, 3, 1, null));
        assertThrows(NullPointerException.class, () -> service.recordBrewingActivity(
                null, WORLD.toString(), 1, 2, 3, 1, T0));
        assertThrows(NullPointerException.class, () -> service.recordBrewingActivity(
                PLAYER, null, 1, 2, 3, 1, T0));
        assertThrows(NullPointerException.class, () -> service.recordBrewingActivity(
                PLAYER, WORLD.toString(), 1, 2, 3, 1, null));

        assertEquals(0L, queryLong("SELECT COUNT(*) FROM life_activity_parents"));
        assertEquals(0L, queryLong("SELECT COUNT(*) FROM life_payout_outbox"));
        assertEquals(0, outboxChanges.get());
        assertTrue(runeCalls.isEmpty());
    }

    @Test
    void smeltingAdvancesMinerQuestSlot() throws Exception {
        SessionGens gens = service.onPlayerSession(PLAYER, WORLD);
        // Freeze MINER as initial main BEFORE the first seed so slot 0 is a miner quest.
        List<LifeCompanionUiService.OutboundFrame> switched = service.handleC2S(PLAYER, WORLD,
                LifeWireCodec.encode(LifeWireCodec.SwitchMainJobs.free(
                        gens.sessionGen(), gens.worldTransitionGen(), "sw-smelt", 0L,
                        DAY, List.of(0))));
        assertEquals(1, ((LifeWireCodec.ActionResult) LifeWireCodec.decode(
                switched.get(0).frame())).outcome());
        assertTrue(service.openUi(PLAYER).success());
        assertEquals(0L, queryLong("SELECT job_id FROM life_daily_quests WHERE player_uuid='"
                + PLAYER + "' AND day_key='" + DAY + "' AND slot=0"));
        long before = queryLong("SELECT progress FROM life_daily_quests WHERE player_uuid='"
                + PLAYER + "' AND day_key='" + DAY + "' AND slot=0");

        ActivityRecordResult result = service.recordSmeltingActivity(
                PLAYER, "RAW_IRON", WORLD.toString(), 10, 64, -3, 1, T0);
        assertEquals(ActivityRecordStatus.ACCEPTED, result.status());
        assertEquals(BranchState.COMPLETED,
                result.branchOutcomes().get(RewardBranch.QUEST_PROGRESS).state());
        assertEquals(before + 1, queryLong(
                "SELECT progress FROM life_daily_quests WHERE player_uuid='"
                        + PLAYER + "' AND day_key='" + DAY + "' AND slot=0"));
    }

    @Test
    void brewingAdvancesAlchemistQuestSlot() throws Exception {
        SessionGens gens = service.onPlayerSession(PLAYER, WORLD);
        // Freeze ALCHEMIST as initial main BEFORE the first seed so slot 0 is an alchemist quest.
        List<LifeCompanionUiService.OutboundFrame> switched = service.handleC2S(PLAYER, WORLD,
                LifeWireCodec.encode(LifeWireCodec.SwitchMainJobs.free(
                        gens.sessionGen(), gens.worldTransitionGen(), "sw-brew", 0L,
                        DAY, List.of(4))));
        assertEquals(1, ((LifeWireCodec.ActionResult) LifeWireCodec.decode(
                switched.get(0).frame())).outcome());
        assertTrue(service.openUi(PLAYER).success());
        assertEquals(4L, queryLong("SELECT job_id FROM life_daily_quests WHERE player_uuid='"
                + PLAYER + "' AND day_key='" + DAY + "' AND slot=0"));
        long before = queryLong("SELECT progress FROM life_daily_quests WHERE player_uuid='"
                + PLAYER + "' AND day_key='" + DAY + "' AND slot=0");

        ActivityRecordResult result = service.recordBrewingActivity(
                PLAYER, WORLD.toString(), 10, 64, -3, 1, T0);
        assertEquals(ActivityRecordStatus.ACCEPTED, result.status());
        assertEquals(BranchState.COMPLETED,
                result.branchOutcomes().get(RewardBranch.QUEST_PROGRESS).state());
        assertEquals(before + 1, queryLong(
                "SELECT progress FROM life_daily_quests WHERE player_uuid='"
                        + PLAYER + "' AND day_key='" + DAY + "' AND slot=0"));
    }
}
