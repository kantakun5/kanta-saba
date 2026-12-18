package dev.fugu.life.ledger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import dev.fugu.life.core.LifePayoutCalculator;
import dev.fugu.life.db.LifeDatabase;
import dev.fugu.life.db.LifeSingleWriterSqliteEngine;
import dev.fugu.life.db.LifeSingleWriterSqliteEngine.OutcomeUnknownException;
import dev.fugu.life.db.LifeSingleWriterSqliteEngine.TxFault;

/**
 * S3 eight-system boundary suite (spec 3.2.1): day boundaries, queue-wait acceptance,
 * writer-started vs accepted-at, commit-after-02:00, pre-commit abort, response loss,
 * clock regression (incl. restart), and unknown COMMIT outcome — plus journal namespace
 * disjointness, idempotent replay vs S3_REQUEST_ID_CONFLICT, and phase-evidence shape.
 */
class S3ClockAndJournalTest {

    @TempDir
    Path tempDir;

    private static final String PLAYER = "00000000-0000-4000-8000-000000000001";

    private LifeSingleWriterSqliteEngine engine;
    private LifeClock clock;
    private RequestJournalService journal;

    @BeforeEach
    void setUp() throws Exception {
        engine = LifeSingleWriterSqliteEngine.open(tempDir.resolve("life.db"));
        clock = new LifeClock(Instant.parse("2026-12-13T01:59:59.999+09:00"));
        journal = new RequestJournalService(engine);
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

    /** One accepted write in the S3 shape: clock upsert + journal in the same transaction. */
    private RequestJournalService.JournalResolution accept(String prefixedId, String kind,
                                                           String fingerprint, Instant acceptedAt,
                                                           long prevVersion, long postVersion,
                                                           String payload) throws Exception {
        String day = LifeClock.dayKey(acceptedAt);
        if (engine.read(conn -> LifeDatabase.isClockRegressed(
                conn, acceptedAt.toEpochMilli(), day)).get()) {
            return new RequestJournalService.JournalResolution(
                    RequestJournalService.JournalMatch.ABSENT, null);
        }
        clock.set(acceptedAt);
        try {
            engine.execute(conn -> {
                LifeDatabase.upsertClock(conn, acceptedAt.toEpochMilli(), day);
                RequestJournalService.insertInTx(conn, new RequestJournalService.JournalRow(
                        PLAYER, prefixedId, kind, LedgerSqlSupport.newTxAttemptToken(), fingerprint,
                        prevVersion, postVersion, acceptedAt.toEpochMilli(), day, "ACCEPTED", payload));
                return null;
            });
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        return journal.resolveIdempotent(PLAYER, prefixedId, kind, fingerprint, acceptedAt.toEpochMilli());
    }

    // System 1: 01:59:59.999 is the previous business day, 02:00:00.000 is the new day.
    @Test
    void system1DayBoundaryAt0200() {
        assertEquals("2026-12-13",
                LifeClock.dayKey(Instant.parse("2026-12-14T01:59:59.999+09:00")));
        assertEquals("2026-12-14",
                LifeClock.dayKey(Instant.parse("2026-12-14T02:00:00.000+09:00")));
        assertEquals("2026-12-14",
                LifePayoutCalculator.dayKey(Instant.parse("2026-12-14T02:00:00.000+09:00")));
        // month/year/leap boundaries stay on the same 02:00 rule
        assertEquals("2024-02-28", LifeClock.dayKey(Instant.parse("2024-02-29T01:00:00+09:00")));
        assertEquals("2024-02-29", LifeClock.dayKey(Instant.parse("2024-02-29T03:00:00+09:00")));
        assertEquals("2026-12-31", LifeClock.dayKey(Instant.parse("2027-01-01T01:00:00+09:00")));
    }

    // Systems 2+3: queue wait / writer-started-before-02:00 but accepted-at-after -> old day refused.
    @Test
    void system2And3AcceptedAtDecidesNotWriterStartedAt() throws Exception {
        Instant writerStarted = Instant.parse("2026-12-14T01:59:59.990+09:00");
        Instant acceptedAfter = Instant.parse("2026-12-14T02:00:00.001+09:00");
        assertEquals("2026-12-13", LifeClock.dayKey(writerStarted));
        // accepted-at lands on the new day: an old-day (2026-12-13) claim must be refused.
        assertFalse(LifeClock.dayKey(acceptedAfter).equals("2026-12-13"));
        // journal row written at the accepted-at instant carries the NEW day_key.
        String fp = LedgerSqlSupport.sha256Hex("sys3");
        accept(RequestJournalService.c2sRequestId("r-sys3"), "quest_claim", fp, acceptedAfter, 0L, 1L, "{}");
        assertEquals("2026-12-14", engine.read(conn -> {
            var watermark = LifeDatabase.readClock(conn);
            return watermark == null ? null : watermark.maxDayKey();
        }).get());
    }

    // System 4: accepted before 02:00, COMMIT wall clock after -> old-day acceptance stands.
    @Test
    void system4CommitAfterRolloverKeepsAcceptedDay() throws Exception {
        Instant acceptedAt = Instant.parse("2026-12-14T01:59:59.999+09:00");
        String fp = LedgerSqlSupport.sha256Hex("sys4");
        accept(RequestJournalService.c2sRequestId("r-sys4"), "quest_claim", fp, acceptedAt, 4L, 5L, "{}");
        // simulate COMMIT completing at 02:00:00.005 (diagnostic only): journal day stays old day
        var resolution = journal.resolveIdempotent(
                PLAYER, "c2s:r-sys4", "quest_claim", fp, Instant.parse("2026-12-14T02:00:01+09:00").toEpochMilli());
        assertEquals(RequestJournalService.JournalMatch.MATCH, resolution.match());
        assertEquals("2026-12-13", resolution.row().dayKey());
        assertEquals("2026-12-13", engine.read(conn -> LifeDatabase.readClock(conn).maxDayKey()).get());
    }

    // System 5: abort before COMMIT -> nothing accepted (no journal, no watermark).
    @Test
    void system5PreCommitAbortLeavesNoTrace() throws Exception {
        String fp = LedgerSqlSupport.sha256Hex("sys5");
        assertThrows(IllegalStateException.class, () -> engine.execute(conn -> {
            LifeDatabase.upsertClock(conn, clock.now().toEpochMilli(), LifeClock.dayKey(clock.now()));
            RequestJournalService.insertInTx(conn, new RequestJournalService.JournalRow(
                    PLAYER, "c2s:r-sys5", "quest_claim", LedgerSqlSupport.newTxAttemptToken(), fp,
                    0L, 1L, clock.now().toEpochMilli(), LifeClock.dayKey(clock.now()), "ACCEPTED", "{}"));
            throw new IllegalStateException("abort before commit");
        }));
        assertEquals(0, queryLong("SELECT COUNT(*) FROM life_request_journal WHERE request_id='c2s:r-sys5'"));
        assertEquals(0, queryLong("SELECT COUNT(*) FROM life_clock_state"));
    }

    // System 6: COMMIT succeeded but response lost -> idempotent replay returns original, no double-apply.
    @Test
    void system6ResponseLossReplaysOriginalResult() throws Exception {
        String fp = LedgerSqlSupport.sha256Hex("sys6");
        accept(RequestJournalService.c2sRequestId("r-sys6"), "free_main_switch", fp, clock.now(),
                2L, 3L, "{\"result\":\"ok\"}");
        var replay = journal.resolveIdempotent(PLAYER, "c2s:r-sys6", "free_main_switch", fp,
                clock.diagnosticNowMs());
        assertEquals(RequestJournalService.JournalMatch.MATCH, replay.match());
        assertEquals("{\"result\":\"ok\"}", replay.row().resultPayloadJson());
        assertEquals(3L, replay.row().postStateVersion());
        assertEquals(1, queryLong("SELECT COUNT(*) FROM life_request_journal WHERE request_id='c2s:r-sys6'"));
    }

    // System 7: regression after restart; free-switch uniqueness + BLOCKED verdict with zero diff.
    @Test
    void system7ClockRegressionAfterRestartBlocksWithZeroDiff() throws Exception {
        String fp13 = LedgerSqlSupport.sha256Hex("sys7-13");
        accept(RequestJournalService.c2sRequestId("r-13"), "free_main_switch", fp13,
                Instant.parse("2026-12-13T10:00:00+09:00"), 0L, 1L, "{}");
        engine.execute(conn -> {
            try (Statement st = conn.createStatement()) {
                st.executeUpdate("INSERT INTO life_free_switch_usage(player_uuid, day_key, request_id, "
                        + "accepted_at_ms) VALUES('" + PLAYER + "','2026-12-13','c2s:r-13',"
                        + Instant.parse("2026-12-13T10:00:00+09:00").toEpochMilli() + ")");
            }
            return null;
        });
        String fp14 = LedgerSqlSupport.sha256Hex("sys7-14");
        accept(RequestJournalService.c2sRequestId("r-14"), "free_main_switch", fp14,
                Instant.parse("2026-12-14T10:00:00+09:00"), 1L, 2L, "{}");
        engine.close();
        // restart on the same file, wall clock falls back to the 13th
        engine = LifeSingleWriterSqliteEngine.open(tempDir.resolve("life.db"));
        journal = new RequestJournalService(engine);
        Instant regressed = Instant.parse("2026-12-13T11:00:00+09:00");
        boolean blocked = engine.read(conn -> LifeDatabase.isClockRegressed(
                conn, regressed.toEpochMilli(), LifeClock.dayKey(regressed))).get();
        assertTrue(blocked);
        // free-switch uniqueness: a second insert for 2026-12-13 still violates the PK forever
        assertThrows(Exception.class, () -> engine.execute(conn -> {
            try (Statement st = conn.createStatement()) {
                st.executeUpdate("INSERT INTO life_free_switch_usage(player_uuid, day_key, request_id, "
                        + "accepted_at_ms) VALUES('" + PLAYER + "','2026-12-13','c2s:again',1)");
            }
            return null;
        }));
        journal.recordClockRegressionDiagnostic("r-again", PLAYER, clock.diagnosticNowMs());
        assertEquals(1, queryLong("SELECT COUNT(*) FROM life_audit_log "
                + "WHERE category='CLOCK_REGRESSION_DETECTED'"));
        // watermark untouched by the diagnostic
        assertEquals("2026-12-14", engine.read(conn -> LifeDatabase.readClock(conn).maxDayKey()).get());
    }

    // System 8: unknown COMMIT outcome -> PENDING_UNKNOWN semantics; durable facts decide after recovery.
    @Test
    void system8UnknownCommitOutcome() throws Exception {
        String fp = LedgerSqlSupport.sha256Hex("sys8");
        engine.setNextFault(TxFault.FAIL_COMMIT_AFTER_WORK);
        assertThrows(OutcomeUnknownException.class, () -> engine.execute(conn -> {
            LifeDatabase.upsertClock(conn, clock.now().toEpochMilli(), LifeClock.dayKey(clock.now()));
            RequestJournalService.insertInTx(conn, new RequestJournalService.JournalRow(
                    PLAYER, "c2s:r-sys8", "quest_claim", LedgerSqlSupport.newTxAttemptToken(), fp,
                    0L, 1L, clock.now().toEpochMilli(), LifeClock.dayKey(clock.now()), "ACCEPTED", "{}"));
            return null;
        }));
        // after POISONED recovery the simulated failure rolled back: journal absent on clean facts
        var resolution = journal.resolveIdempotent(PLAYER, "c2s:r-sys8", "quest_claim", fp,
                clock.diagnosticNowMs());
        assertEquals(RequestJournalService.JournalMatch.ABSENT, resolution.match());
        assertEquals(4, engine.recoverySteps().size());
    }

    @Test
    void journalConflictAuditsAndPreservesOriginal() throws Exception {
        String fp = LedgerSqlSupport.sha256Hex("conflict-orig");
        accept(RequestJournalService.c2sRequestId("r-conf"), "quest_claim", fp, clock.now(),
                0L, 1L, "{\"v\":1}");
        String otherFp = LedgerSqlSupport.sha256Hex("conflict-other");
        var conflict = journal.resolveIdempotent(PLAYER, "c2s:r-conf", "quest_claim", otherFp,
                clock.diagnosticNowMs());
        assertEquals(RequestJournalService.JournalMatch.CONFLICT, conflict.match());
        assertEquals(1, queryLong("SELECT COUNT(*) FROM life_audit_log WHERE category='S3_REQUEST_ID_CONFLICT'"));
        assertEquals(1, queryLong("SELECT COUNT(*) FROM life_request_journal WHERE request_id='c2s:r-conf'"));
        // kind mismatch is also a conflict
        var kindConflict = journal.resolveIdempotent(PLAYER, "c2s:r-conf", "quest_reroll", fp,
                clock.diagnosticNowMs());
        assertEquals(RequestJournalService.JournalMatch.CONFLICT, kindConflict.match());
    }

    @Test
    void fourNamespacesAreDisjointAndBackfillKeySortsBranches() {
        assertEquals("c2s:abc:def", RequestJournalService.c2sRequestId("abc:def"));
        assertEquals("qgen:2026-12-13", RequestJournalService.qgenRequestId("2026-12-13"));
        assertEquals("act:fugu_fishing:op1", RequestJournalService.activityRequestId("fugu_fishing", "op1"));
        String backfill = RequestJournalService.backfillRequestId("fugu_life", "life:solo:v1:2:1/a:1/b",
                List.of("RUNE_XP", "COIN_PAYOUT", "JOB_XP"));
        assertEquals("backfill:fugu_life:life:solo:v1:2:1/a:1/b:COIN_PAYOUT,JOB_XP,RUNE_XP", backfill);
        // disjoint prefixes: no c2s id can equal an act/qgen/backfill key
        assertFalse(backfill.startsWith("c2s:"));
        assertFalse(backfill.startsWith("act:"));
    }

    @Test
    void phaseEvidenceShapeAndUniqueness() throws Exception {
        engine.execute(conn -> {
            LedgerSqlSupport.recordPhase(conn, "biz-1", "B2_DISPATCH_RIGHT", 1, 1,
                    "PENDING_SEND", "IN_FLIGHT", null, null, 1000L);
            return null;
        });
        assertEquals(1, queryLong("SELECT COUNT(*) FROM life_tx_phase_evidence WHERE business_id='biz-1'"));
        // attempt-0 phases must be the unsent phases only (DB CHECK)
        assertThrows(Exception.class, () -> engine.execute(conn -> {
            LedgerSqlSupport.recordPhase(conn, "biz-2", "B2_DISPATCH_RIGHT", 0, 0,
                    "PENDING_SEND", "IN_FLIGHT", null, null, 1001L);
            return null;
        }));
        // (business, phase, attempt, fence) unique
        assertThrows(Exception.class, () -> engine.execute(conn -> {
            LedgerSqlSupport.recordPhase(conn, "biz-1", "B2_DISPATCH_RIGHT", 1, 1,
                    "PENDING_SEND", "IN_FLIGHT", null, null, 1002L);
            return null;
        }));
    }
}
