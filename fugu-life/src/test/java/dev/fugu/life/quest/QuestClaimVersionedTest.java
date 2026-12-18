package dev.fugu.life.quest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.nio.file.Path;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import dev.fugu.life.core.LifeJobId;
import dev.fugu.life.core.LifeQuestDrawer;
import dev.fugu.life.db.LifeSingleWriterSqliteEngine;
import dev.fugu.life.ledger.LedgerSqlSupport;
import dev.fugu.life.ledger.LifeClock;
import dev.fugu.life.ledger.RequestJournalService;
import dev.fugu.life.quest.QuestClaimService.ClaimResult;
import dev.fugu.life.quest.QuestClaimService.Outcome;

/** B-245b: version-checked claim overload (fixed state/def/slot order, replay, conflict). */
class QuestClaimVersionedTest {

    @TempDir
    Path tempDir;

    private static final String PLAYER = "00000000-0000-4000-8000-000000000001";
    private static final String DAY = "2026-12-13";
    private static final Instant T0 = Instant.parse("2026-12-13T10:00:00+09:00");

    private LifeSingleWriterSqliteEngine engine;
    private QuestClaimService claims;

    private static LifeQuestDrawer.QuestCandidate candidate(int tier, int job, String template,
                                                            int goal, long rewardMinor,
                                                            long rewardXp) {
        return new LifeQuestDrawer.QuestCandidate(
                LifeQuestDrawer.QuestTier.fromOrdinal(tier), LifeJobId.fromOrdinal(job), template,
                goal, rewardMinor, rewardXp);
    }

    private static List<LifeQuestDrawer.QuestCandidate> catalog() {
        return List.of(
                candidate(0, 0, "b_miner_coal", 10, 100_000L, 250L),
                candidate(0, 0, "b_miner_stone", 10, 100_000L, 250L),
                candidate(0, 1, "b_chef_wheat", 10, 100_000L, 250L),
                candidate(1, 3, "i_smith_anvil", 5, 250_000L, 600L),
                candidate(1, 3, "i_smith_iron", 5, 250_000L, 600L),
                candidate(1, 3, "i_smith_repair", 5, 250_000L, 600L),
                candidate(2, 0, "e_miner_diamond", 3, 400_000L, 1_200L),
                candidate(2, 4, "e_alch_brew", 3, 400_000L, 1_200L),
                candidate(2, 5, "e_arch_build", 3, 400_000L, 1_200L));
    }

    @BeforeEach
    void setUp() throws Exception {
        engine = LifeSingleWriterSqliteEngine.open(tempDir.resolve("life.db"));
        LifeClock clock = new LifeClock(T0);
        claims = new QuestClaimService(engine, clock,
                version -> version == 1 ? Optional.of(catalog()) : Optional.empty(), () -> false);
        String fingerprint = LifeQuestDrawer.catalogFingerprintSha256(1, catalog());
        engine.execute(conn -> {
            try (Statement st = conn.createStatement()) {
                st.executeUpdate("INSERT INTO life_profiles(player_uuid, state_version, "
                        + "main_jobs_version, updated_at_ms) VALUES('" + PLAYER + "',1,0,"
                        + T0.toEpochMilli() + ")");
                st.executeUpdate("INSERT INTO life_daily_quest_sets(player_uuid, day_key, "
                        + "quest_def_version, catalog_fingerprint_sha256, tax_policy_version, "
                        + "initial_main_job_0, initial_main_job_1, bonus_target_job) VALUES('"
                        + PLAYER + "','" + DAY + "',1,'" + fingerprint
                        + "','v1',0,3,0)");
                st.executeUpdate("INSERT INTO life_daily_quests(player_uuid, day_key, slot, tier, "
                        + "job_id, initial_template_id, template_id, goal, progress, reward_minor, "
                        + "reward_xp, status) VALUES('" + PLAYER + "','" + DAY
                        + "',0,0,0,'b_miner_coal','b_miner_coal',10,10,100000,250,1)");
                st.executeUpdate("INSERT INTO life_daily_quests(player_uuid, day_key, slot, tier, "
                        + "job_id, initial_template_id, template_id, goal, progress, reward_minor, "
                        + "reward_xp, status) VALUES('" + PLAYER + "','" + DAY
                        + "',1,1,3,'i_smith_repair','i_smith_repair',5,5,250000,600,1)");
                st.executeUpdate("INSERT INTO life_daily_quests(player_uuid, day_key, slot, tier, "
                        + "job_id, initial_template_id, template_id, goal, progress, reward_minor, "
                        + "reward_xp, status) VALUES('" + PLAYER + "','" + DAY
                        + "',2,2,4,'e_alch_brew','e_alch_brew',3,3,400000,1200,1)");
            }
            String payload = "{\"dayKey\":\"" + DAY + "\",\"questDefVersion\":1,"
                    + "\"catalogFingerprintSha256\":\"" + fingerprint + "\","
                    + "\"taxPolicyVersion\":\"v1\","
                    + "\"initialTemplateIds\":[\"b_miner_coal\",\"i_smith_repair\",\"e_alch_brew\"],"
                    + "\"bonusTargetJob\":0}";
            RequestJournalService.insertInTx(conn, new RequestJournalService.JournalRow(
                    PLAYER, "qgen:" + DAY, "quest_generate", java.util.UUID.randomUUID().toString(),
                    LedgerSqlSupport.sha256Hex("qgen-seed"), 0L, 1L, T0.toEpochMilli(), DAY,
                    "ACCEPTED", payload));
            return null;
        });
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

    @Test
    void acceptedVersionedClaimReturnsRewardAndPostVersionOnce() throws Exception {
        ClaimResult accepted = claims.claimSlotVersioned(PLAYER, DAY, 0, "v-0", 1L, 1, 0L);
        assertEquals(Outcome.ACCEPTED, accepted.outcome());
        assertEquals("life_quest:" + DAY + ":" + PLAYER + ":0", accepted.payoutBusinessId());
        assertNull(accepted.bonusReservationId());
        assertEquals(250L, accepted.rewardXp());
        assertEquals(2L, accepted.postStateVersion());
        assertEquals(2L, queryLong("SELECT state_version FROM life_profiles WHERE player_uuid='"
                + PLAYER + "'"));

        ClaimResult replay = claims.claimSlotVersioned(PLAYER, DAY, 0, "v-0", 1L, 1, 0L);
        assertEquals(Outcome.DUPLICATE_REPLAY, replay.outcome());
        assertEquals(250L, replay.rewardXp());
        assertEquals(2L, replay.postStateVersion());
        assertEquals(1L, queryLong("SELECT COUNT(*) FROM life_quest_claim_acceptances"));

        // Changed target under the same request id: fingerprint conflict, no new acceptance.
        ClaimResult conflict = claims.claimSlotVersioned(PLAYER, DAY, 0, "v-0", 2L, 1, 5L);
        assertEquals(Outcome.REQUEST_ID_CONFLICT, conflict.outcome());
        assertEquals(1L, queryLong("SELECT COUNT(*) FROM life_quest_claim_acceptances"));
    }

    @Test
    void staleStateDefAndTargetRejectInFixedOrder() throws Exception {
        ClaimResult staleState = claims.claimSlotVersioned(PLAYER, DAY, 0, "v-s", 99L, 99, 99L);
        assertEquals(Outcome.STALE_STATE_VERSION, staleState.outcome());
        assertEquals(1L, staleState.postStateVersion());

        ClaimResult staleDef = claims.claimSlotVersioned(PLAYER, DAY, 0, "v-d", 1L, 99, 99L);
        assertEquals(Outcome.STALE_QUEST_DEF_VERSION, staleDef.outcome());
        assertEquals(1L, staleDef.postStateVersion());

        ClaimResult staleTarget = claims.claimSlotVersioned(PLAYER, DAY, 0, "v-t", 1L, 1, 99L);
        assertEquals(Outcome.STALE_QUEST_SLOT_VERSION, staleTarget.outcome());
        assertEquals(1L, staleTarget.postStateVersion());

        assertEquals(0L, queryLong("SELECT COUNT(*) FROM life_quest_claim_acceptances"));
        assertEquals(1L, queryLong("SELECT state_version FROM life_profiles WHERE player_uuid='"
                + PLAYER + "'"));
    }
}
