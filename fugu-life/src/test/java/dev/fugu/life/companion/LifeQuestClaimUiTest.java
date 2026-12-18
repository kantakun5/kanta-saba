package dev.fugu.life.companion;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
import dev.fugu.life.companion.LifeCompanionUiService.OutboundFrame;
import dev.fugu.life.core.LifeWireCodec;
import dev.fugu.life.ledger.LifeClock;

/**
 * B-245b Slice 1: real QUEST_CLAIM through the Companion UI service
 * (production catalog, version checks, rune-XP 30% grant, outbox callback).
 */
class LifeQuestClaimUiTest {

    @TempDir
    Path tempDir;

    private static final UUID PLAYER = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID WORLD = UUID.fromString("00000000-0000-4000-8000-000000000010");
    private static final String DAY = "2026-12-13";
    private static final Instant T0 = Instant.parse("2026-12-13T10:00:00+09:00");

    private record RuneCall(UUID playerId, long baseXp, String sourceKey, String operationId) {
    }

    private static final class RecordingRuneSpi implements LifeRuneXpSpi {
        final List<RuneCall> calls = new ArrayList<>();

        @Override
        public void grantLifeRuneXp(UUID playerId, long baseXp, String sourceKey,
                                    String operationId) {
            calls.add(new RuneCall(playerId, baseXp, sourceKey, operationId));
        }
    }

    private LifeClock clock;
    private RecordingRuneSpi runeSpi;
    private AtomicInteger outboxChanges;
    private LifeCompanionUiService service;
    private SessionGens gens;

    @BeforeEach
    void setUp() throws Exception {
        clock = new LifeClock(T0);
        runeSpi = new RecordingRuneSpi();
        outboxChanges = new AtomicInteger();
        service = new LifeCompanionUiService(tempDir.resolve("life.db"), clock, false,
                runeSpi, outboxChanges::incrementAndGet);
        gens = service.onPlayerSession(PLAYER, WORLD);
        LifeCompanionUiService.OpenUiResult opened = service.openUi(PLAYER);
        assertTrue(opened.success(), opened.reasonCode());
        assertEquals(1L, opened.stateVersion());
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

    private void execSql(String sql) throws Exception {
        service.engine().execute(conn -> {
            try (Statement st = conn.createStatement()) {
                st.executeUpdate(sql);
            }
            return null;
        });
    }

    private void completeSlot(int slot) throws Exception {
        execSql("UPDATE life_daily_quests SET progress=goal, status=1 WHERE player_uuid='"
                + PLAYER + "' AND day_key='" + DAY + "' AND slot=" + slot);
    }

    private byte[] claimFrame(String requestId, long expected, int slot, int questDef,
                              long target) {
        return LifeWireCodec.encode(new LifeWireCodec.QuestClaim(
                gens.sessionGen(), gens.worldTransitionGen(), requestId, expected, 0L,
                DAY, slot, questDef, target));
    }

    private static LifeWireCodec.ActionResult actionOf(List<OutboundFrame> frames) {
        return (LifeWireCodec.ActionResult) LifeWireCodec.decode(frames.get(0).frame());
    }

    @Test
    void acceptedClaimConfirmsStateAndGrantsRuneOnceReplayDoesNotRefire() throws Exception {
        completeSlot(0);
        byte[] frame = claimFrame("qc-1", 1L, 0, 1, 0L);
        List<OutboundFrame> frames = service.handleC2S(PLAYER, WORLD, frame);
        assertEquals(3, frames.size());
        assertEquals(1, actionOf(frames).outcome());
        assertEquals("OK", actionOf(frames).reasonCode());
        assertEquals(2L, actionOf(frames).latestVersion());
        LifeWireCodec.StatePage page =
                (LifeWireCodec.StatePage) LifeWireCodec.decode(frames.get(1).frame());
        assertEquals(2L, page.stateVersion());
        assertEquals(2L, queryLong("SELECT status FROM life_daily_quests WHERE player_uuid='"
                + PLAYER + "' AND day_key='" + DAY + "' AND slot=0"));
        assertEquals(1L, queryLong("SELECT COUNT(*) FROM life_quest_claim_acceptances "
                + "WHERE player_uuid='" + PLAYER + "'"));
        assertEquals(1L, queryLong("SELECT COUNT(*) FROM life_payout_outbox "
                + "WHERE player_uuid='" + PLAYER + "' AND payout_kind='LIFE_QUEST' "
                + "AND status='PENDING_SEND'"));
        assertEquals(2L, queryLong("SELECT state_version FROM life_profiles WHERE player_uuid='"
                + PLAYER + "'"));
        // Rune grant: floor(250 * 30 / 100) = 75, exactly once.
        assertEquals(1, runeSpi.calls.size());
        assertEquals(new RuneCall(PLAYER, 75L, "life_quest", "life_quest:" + DAY + ":0"),
                runeSpi.calls.get(0));
        assertEquals(1, outboxChanges.get());

        // Idempotent replay: confirmed again, but no second grant/callback/write.
        List<OutboundFrame> replay = service.handleC2S(PLAYER, WORLD, frame);
        assertEquals(1, actionOf(replay).outcome());
        assertEquals(2L, actionOf(replay).latestVersion());
        assertEquals(1, runeSpi.calls.size());
        assertEquals(1, outboxChanges.get());
        assertEquals(1L, queryLong("SELECT COUNT(*) FROM life_quest_claim_acceptances "
                + "WHERE player_uuid='" + PLAYER + "'"));
        assertEquals(2L, queryLong("SELECT state_version FROM life_profiles WHERE player_uuid='"
                + PLAYER + "'"));

        // Same request id, different slot content: fingerprint conflict.
        List<OutboundFrame> conflict = service.handleC2S(PLAYER, WORLD,
                claimFrame("qc-1", 2L, 1, 1, 0L));
        assertEquals(1, conflict.size());
        assertEquals(3, actionOf(conflict).outcome());
        assertEquals("REQUEST_ID_CONFLICT", actionOf(conflict).reasonCode());
        assertEquals(1L, queryLong("SELECT COUNT(*) FROM life_audit_log "
                + "WHERE category='S3_REQUEST_ID_CONFLICT'"));
        assertEquals(1, runeSpi.calls.size());
    }

    @Test
    void staleVersionsRejectInFixedOrderWithoutWrites() throws Exception {
        completeSlot(0);
        List<OutboundFrame> staleState = service.handleC2S(PLAYER, WORLD,
                claimFrame("qc-s1", 99L, 0, 1, 0L));
        assertEquals("STALE_STATE_VERSION", actionOf(staleState).reasonCode());
        assertEquals(1L, actionOf(staleState).latestVersion());

        List<OutboundFrame> staleDef = service.handleC2S(PLAYER, WORLD,
                claimFrame("qc-s2", 1L, 0, 99, 0L));
        assertEquals("STALE_QUEST_DEF_VERSION", actionOf(staleDef).reasonCode());
        assertEquals(1L, actionOf(staleDef).latestVersion());

        List<OutboundFrame> staleTarget = service.handleC2S(PLAYER, WORLD,
                claimFrame("qc-s3", 1L, 0, 1, 99L));
        assertEquals("STALE_QUEST_SLOT_VERSION", actionOf(staleTarget).reasonCode());
        assertEquals(1L, actionOf(staleTarget).latestVersion());

        for (List<OutboundFrame> frames : List.of(staleState, staleDef, staleTarget)) {
            assertEquals(1, frames.size());
            assertEquals(3, actionOf(frames).outcome());
        }
        assertEquals(1L, queryLong("SELECT state_version FROM life_profiles WHERE player_uuid='"
                + PLAYER + "'"));
        assertEquals(0L, queryLong("SELECT COUNT(*) FROM life_quest_claim_acceptances"));
        assertEquals(0L, queryLong("SELECT COUNT(*) FROM life_payout_outbox"));
        assertTrue(runeSpi.calls.isEmpty());
        assertEquals(0, outboxChanges.get());
    }

    @Test
    void clockRegressionBlocksClaimWithoutWrites() throws Exception {
        completeSlot(0);
        clock.set(Instant.parse("2026-12-12T10:00:00+09:00"));
        List<OutboundFrame> frames = service.handleC2S(PLAYER, WORLD,
                claimFrame("qc-clock", 1L, 0, 1, 0L));
        assertEquals(1, frames.size());
        assertEquals("CLOCK_REGRESSION_BLOCKED", actionOf(frames).reasonCode());
        assertEquals(1L, actionOf(frames).latestVersion());
        assertEquals(0L, queryLong("SELECT COUNT(*) FROM life_request_journal "
                + "WHERE request_id='c2s:qc-clock'"));
        assertEquals(0L, queryLong("SELECT COUNT(*) FROM life_quest_claim_acceptances"));
        assertTrue(runeSpi.calls.isEmpty());
        assertEquals(0, outboxChanges.get());
    }

    @Test
    void noopAndNullRuneSpiAreSafeOnAcceptedClaim() throws Exception {
        // Three-argument constructor delegates to NOOP + no-op callback.
        try (LifeCompanionUiService plain = new LifeCompanionUiService(
                tempDir.resolve("plain.db"), new LifeClock(T0), false)) {
            plain.onPlayerSession(PLAYER, WORLD);
            assertTrue(plain.openUi(PLAYER).success());
            plain.engine().execute(conn -> {
                try (Statement st = conn.createStatement()) {
                    st.executeUpdate("UPDATE life_daily_quests SET progress=goal, status=1 "
                            + "WHERE player_uuid='" + PLAYER + "' AND day_key='" + DAY
                            + "' AND slot=0");
                }
                return null;
            });
            List<OutboundFrame> frames = plain.handleC2S(PLAYER, WORLD, LifeWireCodec.encode(
                    new LifeWireCodec.QuestClaim(1L, 1L, "qc-plain", 1L, 0L, DAY, 0, 1, 0L)));
            assertEquals(1, actionOf(frames).outcome());
            assertEquals(2L, actionOf(frames).latestVersion());
        }
        // Explicit nulls are normalised the same way.
        try (LifeCompanionUiService nulls = new LifeCompanionUiService(
                tempDir.resolve("nulls.db"), new LifeClock(T0), false, null, null)) {
            assertTrue(nulls.openUi(PLAYER).success());
        }
    }
}
