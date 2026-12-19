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
 * B-245b Slice 1: {@code recordMiningActivity} end-to-end through the shared
 * engine (job XP, payout outbox, quest progress, invalid material).
 */
class LifeMiningActivityTest {

    @TempDir
    Path tempDir;

    private static final UUID PLAYER = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID WORLD = UUID.fromString("00000000-0000-4000-8000-000000000010");
    private static final String DAY = "2026-12-13";
    private static final Instant T0 = Instant.parse("2026-12-13T10:00:00+09:00");

    private final List<String> runeCalls = new ArrayList<>();
    private AtomicInteger outboxChanges;
    private LifeCompanionUiService service;

    @BeforeEach
    void setUp() throws Exception {
        outboxChanges = new AtomicInteger();
        LifeRuneXpSpi recording = new LifeRuneXpSpi() {
            @Override
            public void grantLifeRuneXp(UUID playerId, long baseXp, String sourceKey,
                                        String operationId) {
                runeCalls.add(operationId + ":" + baseXp);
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

    @Test
    void miningWithoutOpenUiGrantsJobXpAndOutboxAndRejectsUnknownMaterial() throws Exception {
        ActivityRecordResult result = service.recordMiningActivity(
                PLAYER, "STONE", WORLD.toString(), 10, 64, -3, T0);
        assertEquals(ActivityRecordStatus.ACCEPTED, result.status());
        assertEquals(BranchState.COMPLETED,
                result.branchOutcomes().get(RewardBranch.JOB_XP).state());
        assertEquals(BranchState.COMPLETED,
                result.branchOutcomes().get(RewardBranch.COIN_PAYOUT).state());
        // Non-main stone (B-284): base 4 XP halved to 2 XP, no rune branch (LifeRuneListener owns mining rune XP).
        assertEquals(2L, queryLong("SELECT total_xp FROM life_job_progress "
                + "WHERE player_uuid='" + PLAYER + "' AND job_id=0"));
        assertEquals(1L, queryLong("SELECT COUNT(*) FROM life_payout_outbox "
                + "WHERE player_uuid='" + PLAYER + "' AND payout_kind='LIFE_PAY'"));
        assertEquals(300L, queryLong("SELECT gross_minor FROM life_payout_outbox "
                + "WHERE player_uuid='" + PLAYER + "' AND payout_kind='LIFE_PAY'"));
        assertEquals(1, outboxChanges.get());
        assertTrue(runeCalls.isEmpty());

        assertThrows(IllegalArgumentException.class, () -> service.recordMiningActivity(
                PLAYER, "OAK_LOG", WORLD.toString(), 10, 64, -3, T0));
        assertEquals(1L, queryLong("SELECT COUNT(*) FROM life_activity_parents"));
        assertEquals(1, outboxChanges.get());
    }

    @Test
    void diamondOreUsesFrozenMidTierAmounts() throws Exception {
        ActivityRecordResult result = service.recordMiningActivity(
                PLAYER, "DIAMOND_ORE", WORLD.toString(), 1, 2, 3, T0);
        assertEquals(ActivityRecordStatus.ACCEPTED, result.status());
        assertEquals(4_000L, queryLong("SELECT gross_minor FROM life_payout_outbox "
                + "WHERE player_uuid='" + PLAYER + "' AND payout_kind='LIFE_PAY'"));
        // Non-main (B-284): base 45 XP halved, floored to 22 (5,000 remainder carries).
        assertEquals(22L, queryLong("SELECT total_xp FROM life_job_progress "
                + "WHERE player_uuid='" + PLAYER + "' AND job_id=0"));
    }

    @Test
    void miningAdvancesMinerQuestToCompleted() throws Exception {
        SessionGens gens = service.onPlayerSession(PLAYER, WORLD);
        // Freeze MINER as initial main BEFORE the first seed so slot 0 is a miner quest.
        List<LifeCompanionUiService.OutboundFrame> switched = service.handleC2S(PLAYER, WORLD,
                LifeWireCodec.encode(LifeWireCodec.SwitchMainJobs.free(
                        gens.sessionGen(), gens.worldTransitionGen(), "sw-pre", 0L,
                        DAY, List.of(0))));
        assertEquals(1, ((LifeWireCodec.ActionResult) LifeWireCodec.decode(
                switched.get(0).frame())).outcome());
        assertTrue(service.openUi(PLAYER).success());
        assertEquals(0L, queryLong("SELECT job_id FROM life_daily_quests WHERE player_uuid='"
                + PLAYER + "' AND day_key='" + DAY + "' AND slot=0"));

        for (int i = 0; i < 10; i++) {
            ActivityRecordResult mined = service.recordMiningActivity(
                    PLAYER, "STONE", WORLD.toString(), 100 + i, 64, 0, T0);
            assertEquals(ActivityRecordStatus.ACCEPTED, mined.status(), "mine #" + i);
            assertEquals(BranchState.COMPLETED,
                    mined.branchOutcomes().get(RewardBranch.QUEST_PROGRESS).state(),
                    "mine #" + i);
        }
        assertEquals(10L, queryLong("SELECT progress FROM life_daily_quests WHERE player_uuid='"
                + PLAYER + "' AND day_key='" + DAY + "' AND slot=0"));
        assertEquals(1L, queryLong("SELECT status FROM life_daily_quests WHERE player_uuid='"
                + PLAYER + "' AND day_key='" + DAY + "' AND slot=0"));
    }
}
