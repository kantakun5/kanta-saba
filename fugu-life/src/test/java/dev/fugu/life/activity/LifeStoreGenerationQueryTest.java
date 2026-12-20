package dev.fugu.life.activity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import dev.fugu.api.combat.LifeRuneXpSpi;
import dev.fugu.api.life.AttributedActivityRequest;
import dev.fugu.api.life.AttributedActivityResult;
import dev.fugu.api.life.LifeStoreGenerationQuery;
import dev.fugu.api.skill.LifeSkillService.CanonicalParentId;
import dev.fugu.api.skill.LifeSkillService.LifeJobKey;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.life.companion.LifeCompanionUiService;
import dev.fugu.life.db.LifeSingleWriterSqliteEngine;
import dev.fugu.life.ledger.LedgerSqlSupport;
import dev.fugu.life.ledger.LifeClock;

/**
 * B-302 patrol D P1-2: read-only Life store generation inquiry against a temp DB with a fixed
 * clock — empty store zeros, values advance after acceptance, closed engine fails closed, and
 * queries never write (clock/activity rows unchanged).
 */
class LifeStoreGenerationQueryTest {

    @TempDir
    Path tempDir;

    private static final UUID PLAYER = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final String DAY = "2026-12-13";
    private static final Instant T0 = Instant.parse("2026-12-13T10:00:00+09:00");

    private LifeSingleWriterSqliteEngine engine;
    private LifeClock clock;
    private LifeActivityService service;
    private LifeStoreGenerationQueryImpl generationQuery;

    @BeforeEach
    void setUp() throws Exception {
        engine = LifeSingleWriterSqliteEngine.open(tempDir.resolve("life.db"));
        clock = new LifeClock(T0);
        ActionPricingTable table = new ActionPricingTable();
        LifeMinionPricing.registerInto(table);
        service = new LifeActivityService(engine, RegisteredSourceRegistry.createDefault(), table,
                clock, version -> Optional.empty(), () -> false);
        generationQuery = new LifeStoreGenerationQueryImpl(engine);
    }

    @AfterEach
    void tearDown() {
        if (engine != null) {
            engine.close();
        }
    }

    private static AttributedActivityRequest request(String seed) {
        return new AttributedActivityRequest(
                "fugu_minions",
                "minion-xp-" + LedgerSqlSupport.sha256Hex("op-" + seed),
                new CanonicalParentId("minion", "xp", List.of(
                        PLAYER.toString(), "42_1",
                        LedgerSqlSupport.sha256Hex("event-" + seed).substring(0, 32))),
                PLAYER, LifeJobKey.MINER, "minion_action_miner", 10,
                T0, 1, LedgerSqlSupport.sha256Hex("digest-" + seed), DAY);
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
        Map<String, Long> counts = new LinkedHashMap<>();
        for (String table : List.of(
                "life_activity_parents", "life_activity_branch_reservations",
                "life_activity_branch_claims", "life_request_journal",
                "life_profiles", "life_job_progress", "life_clock_state", "life_audit_log")) {
            counts.put(table, queryLong("SELECT COUNT(*) FROM " + table));
        }
        return counts;
    }

    private String clockRow() throws Exception {
        return queryString("SELECT max_accepted_at_ms || '/' || max_day_key FROM life_clock_state");
    }

    @Test
    void emptyDbReportsZeroGenerationAndWritesNothing() throws Exception {
        Map<String, Long> before = snapshotCounts();
        LifeStoreGenerationQuery.LookupResult result = generationQuery.query();
        assertTrue(result.ok());
        assertEquals(FuguErrorCode.OK, result.errorCode());
        assertEquals(0L, result.clockWatermarkMaxAcceptedAtMs());
        assertNull(result.clockWatermarkMaxDayKey());
        assertEquals(0L, result.maxActivitySeq());
        assertEquals(0L, result.maxAcceptedAtMs());
        assertEquals(0L, result.activityParentCount());
        assertEquals(before, snapshotCounts());
        assertNull(clockRow());
    }

    @Test
    void generationAdvancesAfterAcceptanceAndQueryWritesNothing() throws Exception {
        assertEquals(AttributedActivityResult.Status.CONFIRMED,
                service.recordAttributedActivity(request("gen-1")).status());

        LifeStoreGenerationQuery.LookupResult first = generationQuery.query();
        assertTrue(first.ok());
        assertEquals(T0.toEpochMilli(), first.clockWatermarkMaxAcceptedAtMs());
        assertEquals(DAY, first.clockWatermarkMaxDayKey());
        assertEquals(1L, first.maxActivitySeq());
        assertEquals(T0.toEpochMilli(), first.maxAcceptedAtMs());
        assertEquals(1L, first.activityParentCount());

        Map<String, Long> before = snapshotCounts();
        String clockBefore = clockRow();
        assertEquals(first, generationQuery.query());
        assertEquals(before, snapshotCounts());
        assertEquals(clockBefore, clockRow());

        assertEquals(AttributedActivityResult.Status.CONFIRMED,
                service.recordAttributedActivity(request("gen-2")).status());
        LifeStoreGenerationQuery.LookupResult second = generationQuery.query();
        assertTrue(second.ok());
        assertEquals(2L, second.maxActivitySeq());
        assertEquals(2L, second.activityParentCount());
        assertEquals(T0.toEpochMilli(), second.maxAcceptedAtMs());
        assertEquals(T0.toEpochMilli(), second.clockWatermarkMaxAcceptedAtMs());
        assertEquals(DAY, second.clockWatermarkMaxDayKey());
    }

    @Test
    void closedEngineFailsClosed() {
        engine.close();
        LifeStoreGenerationQuery.LookupResult result = generationQuery.query();
        assertFalse(result.ok());
        assertEquals(FuguErrorCode.INTERNAL, result.errorCode());
        assertNotNull(result.detail());
        assertEquals(0L, result.maxActivitySeq());
        assertEquals(0L, result.activityParentCount());
    }

    @Test
    void noopFailsClosed() {
        LifeStoreGenerationQuery.LookupResult result = LifeStoreGenerationQuery.NOOP.query();
        assertFalse(result.ok());
        assertEquals(FuguErrorCode.INTERNAL, result.errorCode());
    }

    @Test
    void productionWiringThroughCompanionUiService() throws Exception {
        try (LifeCompanionUiService ui = new LifeCompanionUiService(
                tempDir.resolve("ui.db"), new LifeClock(T0), false,
                LifeRuneXpSpi.NOOP, () -> { })) {
            LifeStoreGenerationQuery.LookupResult empty = ui.storeGenerationQuery().query();
            assertTrue(empty.ok());
            assertEquals(0L, empty.activityParentCount());
            assertEquals(AttributedActivityResult.Status.CONFIRMED,
                    ui.externalSkillService().recordAttributedActivity(request("gen-prod")).status());
            LifeStoreGenerationQuery.LookupResult after = ui.storeGenerationQuery().query();
            assertTrue(after.ok());
            assertEquals(1L, after.maxActivitySeq());
            assertEquals(1L, after.activityParentCount());
            assertEquals(T0.toEpochMilli(), after.clockWatermarkMaxAcceptedAtMs());
            assertEquals(DAY, after.clockWatermarkMaxDayKey());
        }
    }
}
